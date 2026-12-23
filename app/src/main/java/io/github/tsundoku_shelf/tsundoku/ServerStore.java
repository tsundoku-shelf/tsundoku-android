package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Stores the base URL of the user's Tsundoku server and normalises user input. */
final class ServerStore {
    private static final String PREFS = "tsundoku";
    private static final String KEY_SERVER_URL = "server_url";
    private static final String KEY_BAR_LIGHT = "bar_light";
    private static final String KEY_BAR_DARK = "bar_dark";
    private static final String KEY_THEME_SYNC_RELAUNCH = "theme_sync_relaunch";

    private static final Pattern HEX = Pattern.compile("^[0-9a-fA-F]{6}$");

    private ServerStore() {}

    /** Thrown by {@link #normalise} when the input cannot be used as a server address. */
    static final class InvalidUrlException extends Exception {
        /** True when the input was a well-formed http:// address (not supported, HTTPS is required). */
        final boolean insecure;

        InvalidUrlException(boolean insecure) {
            super(insecure ? "http" : "invalid");
            this.insecure = insecure;
        }
    }

    /** Returns the stored base URL without trailing slash (e.g. https://books.example.com), or null. */
    static String getBaseUrl(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String url = prefs.getString(KEY_SERVER_URL, null);
        return (url == null || url.isEmpty()) ? null : url;
    }

    /** Returns the URL the TWA starts on (base URL plus "/"), or null if no server is configured. */
    static String getLaunchUrl(Context context) {
        String base = getBaseUrl(context);
        return base == null ? null : base + "/";
    }

    /**
     * Returns the system bar colours reported by the web app as {light, dark} opaque ARGB ints
     * (light = phone in light mode, dark = phone in dark mode), or null when none are stored.
     */
    static int[] getBarColors(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.contains(KEY_BAR_LIGHT) || !prefs.contains(KEY_BAR_DARK)) {
            return null;
        }
        return new int[] {prefs.getInt(KEY_BAR_LIGHT, 0), prefs.getInt(KEY_BAR_DARK, 0)};
    }

    /** Parses a bar colour sent by the web app (exactly RRGGBB) to opaque ARGB, or null. */
    static Integer parseHexColor(String hex) {
        if (hex == null || !HEX.matcher(hex).matches()) {
            return null;
        }
        return 0xFF000000 | Integer.parseInt(hex, 16);
    }

    /** Stores the bar colours (opaque ARGB ints) for light and dark phone mode. */
    static void setBarColors(Context context, int light, int dark) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_BAR_LIGHT, light).putInt(KEY_BAR_DARK, dark).apply();
    }

    /** Returns the wall-clock time (ms) of the last relaunch by ThemeSyncActivity, or 0 if none. */
    static long getLastThemeSyncRelaunch(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_THEME_SYNC_RELAUNCH, 0L);
    }

    /** Remembers that ThemeSyncActivity relaunched the app at {@code timeMillis}. */
    static void setLastThemeSyncRelaunch(Context context, long timeMillis) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_THEME_SYNC_RELAUNCH, timeMillis).apply();
    }

    /** Forgets the stored bar colours (back to the manifest defaults). */
    static void clearBarColors(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_BAR_LIGHT).remove(KEY_BAR_DARK).apply();
    }

    /**
     * Returns {@code uri} when it is an https URL with the same scheme, host and port as the stored
     * server (no user info), otherwise null.
     */
    static Uri sameOriginOrNull(Context context, Uri uri) {
        String base = getBaseUrl(context);
        if (uri == null || base == null) {
            return null;
        }
        Uri server = Uri.parse(base);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || uri.getHost() == null || server.getHost() == null
                || !uri.getHost().equalsIgnoreCase(server.getHost())
                || effectivePort(uri) != effectivePort(server)) {
            return null;
        }
        return uri;
    }

    private static int effectivePort(Uri uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }

    static void setBaseUrl(Context context, String baseUrl) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SERVER_URL, baseUrl).apply();
    }

    /**
     * Turns what the user typed into a base URL of the form {@code https://host[:port]}: trims,
     * adds https:// when no scheme is given, drops path, query and fragment. Plain http is
     * rejected because Trusted Web Activities (and the app's network policy) require HTTPS.
     */
    static String normalise(String input) throws InvalidUrlException {
        String s = input == null ? "" : input.trim();
        if (s.isEmpty()) {
            throw new InvalidUrlException(false);
        }
        if (!s.contains("://")) {
            s = "https://" + s;
        }
        URI uri;
        try {
            uri = new URI(s);
        } catch (URISyntaxException e) {
            throw new InvalidUrlException(false);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isEmpty() || uri.getUserInfo() != null) {
            throw new InvalidUrlException(false);
        }
        if (scheme.equals("http")) {
            throw new InvalidUrlException(true);
        }
        if (!scheme.equals("https")) {
            throw new InvalidUrlException(false);
        }
        StringBuilder base = new StringBuilder("https://").append(host.toLowerCase(Locale.ROOT));
        if (uri.getPort() != -1 && uri.getPort() != 443) {
            base.append(':').append(uri.getPort());
        }
        return base.toString();
    }
}
