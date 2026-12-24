package io.github.tsundoku_shelf.tsundoku;

import android.net.Uri;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Safe names for downloaded (and, in the legacy app, uploaded) files. */
final class FileNames {
    private static final int MAX_NAME = 100;
    private static final Pattern NAME_EXTENDED =
            Pattern.compile("filename\\*\\s*=\\s*UTF-8''([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME_PLAIN = Pattern.compile(
            "filename\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^;]+))", Pattern.CASE_INSENSITIVE);

    private FileNames() {}

    /** From Content-Disposition (may be null), else the last path segment of the URL. */
    static String forDownload(String disposition, String url) {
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
            name = Uri.parse(url).getLastPathSegment();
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

    /** A file in {@code dir} that does not exist yet: "name", else "name (1)" and so on. */
    static File unused(File dir, String name) {
        File file = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; file.exists(); i++) {
            file = new File(dir, stem + " (" + i + ")" + extension);
        }
        return file;
    }
}
