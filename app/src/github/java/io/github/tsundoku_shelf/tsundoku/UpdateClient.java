package io.github.tsundoku_shelf.tsundoku;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Network side of the updater (GitHub APK only): release lookup, download, checksum. */
final class UpdateClient {
    /** Release assets must come from this repository's release downloads. */
    private static final String DOWNLOAD_PREFIX =
            "https://github.com/tsundoku-shelf/tsundoku-android/releases/download/";
    static final String LATEST_URL =
            "https://api.github.com/repos/tsundoku-shelf/tsundoku-android/releases/latest";
    static final int MAX_CHANGELOG = 4000;
    private static final int TIMEOUT_MS = 10_000;
    private static final Pattern TAG = Pattern.compile("^v?(\\d{1,5})\\.(\\d{1,2})\\.(\\d{1,2})(?:[-+].*)?$");

    /** Error with a user-readable message resource. */
    static final class UpdateException extends Exception {
        @StringRes final int messageRes;
        final int arg;

        UpdateException(@StringRes int messageRes, int arg) {
            super("update error " + messageRes);
            this.messageRes = messageRes;
            this.arg = arg;
        }

        UpdateException(@StringRes int messageRes) {
            this(messageRes, 0);
        }
    }

    /** The latest release as far as the updater cares. */
    static final class Release {
        final String versionName;
        final int versionCode;
        final String apkName;
        final String apkUrl;
        final String sumsUrl;
        /** Changelog part of the release notes (plain Markdown); empty when there is none. */
        final String changelog;

        Release(String versionName, int versionCode, String apkName, String apkUrl, String sumsUrl,
                String changelog) {
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.sumsUrl = sumsUrl;
            this.changelog = changelog == null ? "" : changelog;
        }
    }

    interface Progress {
        void onProgress(long done, long total);
    }

    private UpdateClient() {}

    /** Blocking; call from a background thread. */
    @NonNull
    static Release fetchLatest() throws UpdateException {
        String body;
        try {
            HttpURLConnection c = open(LATEST_URL);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            try {
                int code = c.getResponseCode();
                if (code == 403 || code == 429) {
                    throw new UpdateException(R.string.update_error_rate_limited);
                }
                if (code == 404) {
                    throw new UpdateException(R.string.update_error_no_release);
                }
                if (code != 200) {
                    throw new UpdateException(R.string.update_error_http, code);
                }
                body = readAll(c.getInputStream());
            } finally {
                c.disconnect();
            }
        } catch (IOException e) {
            throw new UpdateException(R.string.update_error_offline);
        }
        return parseRelease(body);
    }

    @NonNull
    static Release parseRelease(String json) throws UpdateException {
        try {
            JSONObject o = new JSONObject(json);
            if (o.optBoolean("draft") || o.optBoolean("prerelease")) {
                throw new UpdateException(R.string.update_error_bad_release);
            }
            Matcher m = TAG.matcher(o.getString("tag_name"));
            if (!m.matches()) {
                throw new UpdateException(R.string.update_error_bad_release);
            }
            int major = Integer.parseInt(m.group(1));
            int minor = Integer.parseInt(m.group(2));
            int patch = Integer.parseInt(m.group(3));
            // versionCode = major * 10000 + minor * 100 + patch, so each part has a fixed range.
            if (major < 0 || major > 20000 || minor < 0 || minor > 99 || patch < 0 || patch > 99) {
                throw new UpdateException(R.string.update_error_bad_release);
            }
            String version = major + "." + minor + "." + patch;
            String apkName = "tsundoku_" + version + "_android.apk";
            String apkUrl = null;
            String sumsUrl = null;
            JSONArray assets = o.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String name = a.optString("name");
                String url = a.optString("browser_download_url");
                if (apkName.equals(name)) {
                    apkUrl = url;
                } else if ("SHA256SUMS".equals(name)) {
                    sumsUrl = url;
                }
            }
            if (apkUrl == null || sumsUrl == null
                    || !apkUrl.startsWith(DOWNLOAD_PREFIX) || !sumsUrl.startsWith(DOWNLOAD_PREFIX)) {
                throw new UpdateException(R.string.update_error_bad_release);
            }
            return new Release(version, major * 10000 + minor * 100 + patch, apkName, apkUrl, sumsUrl,
                    extractChangelog(o.optString("body", "")));
        } catch (JSONException | NumberFormatException e) {
            throw new UpdateException(R.string.update_error_bad_release);
        }
    }

    /**
     * The changelog part of the release notes: the text after the "## Changes" heading up to the
     * next "## " heading (the release workflow writes "## Install" and GitHub's generated
     * "## What's Changed" after it). Empty when the marker is missing.
     */
    @NonNull
    static String extractChangelog(String body) {
        if (body == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean in = false;
        for (String line : body.split("\\r?\\n", -1)) {
            if (line.startsWith("## ")) {
                if (in) {
                    break;
                }
                in = line.substring(3).trim().equalsIgnoreCase("Changes");
                continue;
            }
            if (in) {
                sb.append(line).append('\n');
            }
        }
        String text = sb.toString().trim();
        if (text.length() > MAX_CHANGELOG) {
            text = text.substring(0, MAX_CHANGELOG).trim() + "…";
        }
        return text;
    }

    /**
     * Downloads the APK into {@code target} and verifies it against SHA256SUMS. Blocking. The file
     * is deleted when anything fails.
     */
    static void download(Release r, File target, Progress progress) throws UpdateException {
        try {
            String sums;
            HttpURLConnection sc = open(r.sumsUrl);
            try {
                if (sc.getResponseCode() != 200) {
                    throw new UpdateException(R.string.update_error_http, sc.getResponseCode());
                }
                sums = readAll(sc.getInputStream());
            } finally {
                sc.disconnect();
            }
            String expected = expectedHash(sums, r.apkName);
            if (expected == null) {
                throw new UpdateException(R.string.update_error_bad_release);
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HttpURLConnection c = open(r.apkUrl);
            try {
                if (c.getResponseCode() != 200) {
                    throw new UpdateException(R.string.update_error_http, c.getResponseCode());
                }
                long total = c.getContentLengthLong();
                try (InputStream in = c.getInputStream();
                     OutputStream out = new FileOutputStream(target)) {
                    byte[] buf = new byte[16 * 1024];
                    long done = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        digest.update(buf, 0, n);
                        done += n;
                        progress.onProgress(done, total);
                    }
                }
            } finally {
                c.disconnect();
            }
            if (!expected.equals(hex(digest.digest()))) {
                throw new UpdateException(R.string.update_error_checksum);
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            throw new UpdateException(R.string.update_error_offline);
        } catch (NoSuchAlgorithmException e) {
            target.delete();
            throw new UpdateException(R.string.update_error_checksum);
        } catch (UpdateException e) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            throw e;
        }
    }

    /** Finds "hash  filename" (sha256sum format, optional '*' before the name) and returns the hash. */
    static String expectedHash(String sums, String fileName) {
        for (String line : sums.split("\\r?\\n")) {
            String[] parts = line.trim().split("\\s+", 2);
            if (parts.length != 2) {
                continue;
            }
            String name = parts[1].startsWith("*") ? parts[1].substring(1) : parts[1];
            if (name.equals(fileName) && parts[0].matches("[0-9a-fA-F]{64}")) {
                return parts[0].toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "tsundoku-android/" + BuildConfig.VERSION_NAME);
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 1024 * 1024) {
                    throw new IOException("response too large");
                }
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}
