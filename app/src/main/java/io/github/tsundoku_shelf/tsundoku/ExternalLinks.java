package io.github.tsundoku_shelf.tsundoku;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.Locale;

/** Hands links that leave the web app to other apps. */
final class ExternalLinks {
    private ExternalLinks() {}

    /** New windows and mail links leave the app (https and mailto only). */
    static void open(Context context, String url) {
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("mailto")) {
            return;
        }
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, uri.normalizeScheme())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, R.string.no_app, Toast.LENGTH_LONG).show();
        }
    }
}
