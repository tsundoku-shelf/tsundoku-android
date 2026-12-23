package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.net.Uri;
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
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Saves files the page offers for download to the app's own download folder (no permission needed). */
final class Downloads {
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final int MAX_NAME = 100;
    private static final Pattern NAME_EXTENDED =
            Pattern.compile("filename\\*\\s*=\\s*UTF-8''([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME_PLAIN = Pattern.compile(
            "filename\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^;]+))", Pattern.CASE_INSENSITIVE);

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private Downloads() {}

    /** Streams the response body to a file in the background and reports the result with a toast. */
    static void save(Context context, WebResponse response) {
        final Context app = context.getApplicationContext();
        final InputStream body = response.body;
        if (body == null) {
            toast(app, app.getString(R.string.legacy_download_failed));
            return;
        }
        response.setReadTimeoutMillis(READ_TIMEOUT_MS);
        final String name = fileName(response);
        toast(app, app.getString(R.string.legacy_download_started, name));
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
                File target = unused(dir, name);
                if (!part.renameTo(target)) {
                    throw new IOException("rename failed");
                }
                toast(app, app.getString(R.string.legacy_download_done, target.getAbsolutePath()));
            } catch (IOException | RuntimeException e) {
                if (part != null) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                }
                toast(app, app.getString(R.string.legacy_download_failed));
            }
        });
    }

    private static void toast(Context app, String text) {
        new Handler(Looper.getMainLooper())
                .post(() -> Toast.makeText(app, text, Toast.LENGTH_LONG).show());
    }

    private static File unused(File dir, String name) {
        File file = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; file.exists(); i++) {
            file = new File(dir, stem + " (" + i + ")" + extension);
        }
        return file;
    }

    /** From Content-Disposition, else the last path segment of the URL. */
    private static String fileName(WebResponse response) {
        String disposition = null;
        for (Map.Entry<String, String> header : response.headers.entrySet()) {
            if ("Content-Disposition".equalsIgnoreCase(header.getKey())) {
                disposition = header.getValue();
            }
        }
        String name = null;
        if (disposition != null) {
            Matcher m = NAME_EXTENDED.matcher(disposition);
            if (m.find()) {
                try {
                    // URLDecoder treats "+" as a space, which this encoding does not.
                    name = URLDecoder.decode(m.group(1).trim().replace("+", "%2B"), "UTF-8");
                } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
                    name = null;
                }
            }
            if (name == null) {
                m = NAME_PLAIN.matcher(disposition);
                if (m.find()) {
                    name = m.group(1) != null ? m.group(1) : m.group(2);
                }
            }
        }
        if (name == null) {
            name = Uri.parse(response.uri).getLastPathSegment();
        }
        return sanitise(name);
    }

    /** A safe plain file name: no path separators, control or reserved characters, no leading dot. */
    static String sanitise(String name) {
        String safe = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (safe.startsWith(".")) {
            safe = safe.substring(1);
        }
        if (safe.length() > MAX_NAME) {
            // Keep the end, it has the extension.
            safe = safe.substring(safe.length() - MAX_NAME);
        }
        return safe.isEmpty() ? "download" : safe;
    }
}
