package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.mozilla.geckoview.WebResponse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Saves files the page offers for download to the app's own download folder (no permission needed). */
final class Downloads {
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private Downloads() {}

    /** Streams the response body to a file in the background and reports the result with a toast. */
    static void save(Context context, WebResponse response) {
        final Context app = context.getApplicationContext();
        final InputStream body = response.body;
        if (body == null) {
            toast(app, app.getString(R.string.download_failed));
            return;
        }
        response.setReadTimeoutMillis(READ_TIMEOUT_MS);
        final String name = fileName(response);
        toast(app, app.getString(R.string.download_started, name));
        EXECUTOR.execute(() -> {
            File part = null;
            try (InputStream in = body) {
                File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
                    throw new IOException("no download folder");
                }
                part = File.createTempFile("download", ".part", dir);
                try (OutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                }
                File target = FileNames.unused(dir, name);
                if (!part.renameTo(target)) {
                    throw new IOException("rename failed");
                }
                toast(app, app.getString(R.string.download_done, target.getAbsolutePath()));
            } catch (IOException | RuntimeException e) {
                if (part != null) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                }
                toast(app, app.getString(R.string.download_failed));
            }
        });
    }

    private static void toast(Context app, String text) {
        new Handler(Looper.getMainLooper())
                .post(() -> Toast.makeText(app, text, Toast.LENGTH_LONG).show());
    }

    private static String fileName(WebResponse response) {
        String disposition = null;
        for (Map.Entry<String, String> header : response.headers.entrySet()) {
            if ("Content-Disposition".equalsIgnoreCase(header.getKey())) {
                disposition = header.getValue();
            }
        }
        return FileNames.forDownload(disposition, response.uri);
    }
}
