package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Stores the base URL of the user's Tsundoku server and normalises user input. */
final class ServerStore {
    private static final String PREFS = "tsundoku";
    private static final String KEY_SERVER_URL = "server_url";
    private static final String KEY_BAR_COLOR = "bar_color";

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

    /** Bar colour choices: 0 = automatic (phone setting), otherwise a fixed ARGB colour. */
    static final int BAR_AUTOMATIC = 0;
    static final int BAR_PAPER_LIGHT = 0xFFF7F5F0;
    static final int BAR_PAPER_DARK = 0xFF1A1916;
    static final int BAR_INK_LIGHT = 0xFF111111;
    static final int BAR_INK_DARK = 0xFF000000;

    /** Returns the chosen system bar colour (one of the BAR_* constants), default automatic. */
    static int getBarColor(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_BAR_COLOR, BAR_AUTOMATIC);
    }

    static void setBarColor(Context context, int color) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_BAR_COLOR, color).apply();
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
