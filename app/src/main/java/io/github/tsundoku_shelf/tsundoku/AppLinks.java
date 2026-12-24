package io.github.tsundoku_shelf.tsundoku;

import android.net.Uri;

/**
 * The web app's links to the app: {@code intent://bar?light=RRGGBB&dark=RRGGBB},
 * {@code intent://app/server} and {@code intent://app/update} (with scheme=tsundoku), or the same as
 * tsundoku:// URLs. Parsing only: the caller checks which page the link comes from.
 */
final class AppLinks {
    enum Action { BAR, SERVER, UPDATE }

    static final class Link {
        final Action action;
        /** Bar colours (opaque ARGB) of a BAR link, for a light and a dark phone. */
        final int light;
        final int dark;

        private Link(Action action, int light, int dark) {
            this.action = action;
            this.light = light;
            this.dark = dark;
        }
    }

    private AppLinks() {}

    /** The action of an intent: or tsundoku: URL, or null when it is none of ours. */
    static Link parse(Uri uri) {
        if (!uri.isHierarchical()) {
            return null;
        }
        if ("intent".equalsIgnoreCase(uri.getScheme())) {
            String fragment = uri.getEncodedFragment();
            if (fragment == null || !fragment.startsWith("Intent;")
                    || !fragment.contains(";scheme=tsundoku;")) {
                return null;
            }
        }
        String path = path(uri);
        if ("bar".equals(uri.getHost())) {
            Integer light = ServerStore.parseHexColor(uri.getQueryParameter("light"));
            Integer dark = ServerStore.parseHexColor(uri.getQueryParameter("dark"));
            if (light != null && dark != null) {
                return new Link(Action.BAR, light, dark);
            }
        } else if ("app".equals(uri.getHost()) && "/server".equals(path)) {
            return new Link(Action.SERVER, 0, 0);
        } else if ("app".equals(uri.getHost()) && "/update".equals(path)) {
            return new Link(Action.UPDATE, 0, 0);
        }
        return null;
    }

    /** The path without a trailing slash. */
    static String path(Uri uri) {
        String path = uri.getPath();
        if (path != null && path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }
}
