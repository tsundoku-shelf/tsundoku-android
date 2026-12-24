package io.github.tsundoku_shelf.tsundoku;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.webkit.CookieManager;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Saves files the page offers for download: to the public Downloads folder, before Android 10 to the
 * app's own download folder (no permission needed either way). Downloads from the server go through
 * Android's DownloadManager; files the page made itself (blob: URLs) are written here.
 */
final class Downloads {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    /** DownloadManager ids still to be reported; main thread only. */
    private static final Set<Long> PENDING = new HashSet<>();
    private static boolean receiving;

    private Downloads() {}

    /** A download from the server, with the web view's cookies (the sign-in) and user agent. */
    static void enqueue(Context context, String url, String userAgent, String disposition,
            String mimeType) {
        Context app = context.getApplicationContext();
        String name = FileNames.forDownload(disposition, url);
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) {
                request.addRequestHeader("Cookie", cookies);
            }
            if (userAgent != null) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            if (mimeType != null && !mimeType.isEmpty()) {
                request.setMimeType(mimeType);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            } else {
                request.setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, name);
            }
            receive(app);
            PENDING.add(app.getSystemService(DownloadManager.class).enqueue(request));
            toast(app, app.getString(R.string.download_started, name));
        } catch (RuntimeException e) { // No or disabled DownloadManager, no storage.
            toast(app, app.getString(R.string.download_failed));
        }
    }

    /** Registers (once) for DownloadManager's "finished" broadcast. */
    @SuppressWarnings("UnspecifiedRegisterReceiverFlag") // The flag exists from Android 13.
    private static void receive(Context app) {
        if (receiving) {
            return;
        }
        receiving = true;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                report(context, intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1));
            }
        };
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        // Exported: the sender is the download provider, another app. The status is read back from
        // DownloadManager, so a forged broadcast cannot report anything untrue.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            app.registerReceiver(receiver, filter);
        }
    }

    private static void report(Context context, long id) {
        if (!PENDING.contains(id)) {
            return;
        }
        DownloadManager manager = context.getSystemService(DownloadManager.class);
        try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor == null || !cursor.moveToFirst()) {
                PENDING.remove(id);
                toast(context, context.getString(R.string.download_failed));
                return;
            }
            int status = cursor.getInt(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            if (status == DownloadManager.STATUS_FAILED) {
                PENDING.remove(id);
                toast(context, context.getString(R.string.download_failed));
            } else if (status == DownloadManager.STATUS_SUCCESSFUL) {
                PENDING.remove(id);
                String local = cursor.getString(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
                String file = local == null ? null : Uri.parse(local).getLastPathSegment();
                toast(context, context.getString(R.string.download_done,
                        Environment.DIRECTORY_DOWNLOADS + (file == null ? "" : "/" + file)));
            }
        }
    }

    /** Writes a file the page made itself, in the background. */
    static void save(Context context, String name, String mimeType, byte[] data) {
        Context app = context.getApplicationContext();
        String safe = FileNames.sanitise(name);
        EXECUTOR.execute(() -> {
            try {
                String where = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? writeShared(app, safe, mimeType, data) : writeOwn(app, safe, data);
                toast(app, app.getString(R.string.download_done, where));
            } catch (IOException | RuntimeException e) {
                toast(app, app.getString(R.string.download_failed));
            }
        });
    }

    /** Android 10+: the public Downloads folder through MediaStore, which keeps names unique. */
    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static String writeShared(Context app, String name, String mimeType, byte[] data)
            throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        ContentResolver resolver = app.getContentResolver();
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("no download folder");
        }
        boolean done = false;
        try {
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("cannot write");
                }
                out.write(data);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            done = true;
        } finally {
            if (!done) {
                resolver.delete(uri, null, null);
            }
        }
        return Environment.DIRECTORY_DOWNLOADS + "/" + name;
    }

    private static String writeOwn(Context app, String name, byte[] data) throws IOException {
        File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
            throw new IOException("no download folder");
        }
        File target = FileNames.unused(dir, name);
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(data);
        }
        return target.getAbsolutePath();
    }

    static void toast(Context context, String text) {
        Context app = context.getApplicationContext();
        new Handler(Looper.getMainLooper())
                .post(() -> Toast.makeText(app, text, Toast.LENGTH_LONG).show());
    }
}
