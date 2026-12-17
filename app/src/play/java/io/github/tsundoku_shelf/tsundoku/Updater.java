package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/** Google Play build: updates come through Play, so there is no built-in updater. */
final class Updater {
    static final String EXTRA_SKIP_PROMPT = "io.github.tsundoku_shelf.tsundoku.SKIP_UPDATE_PROMPT";

    private Updater() {}

    static void checkInBackground(Context context) {}

    static boolean promptIfDue(Activity activity) {
        return false;
    }

    /**
     * Opens the app's Play Store page. With {@code fromApp} (requested by the web app, whose tab
     * the browser closed) the app is relaunched first so the user returns to it from the store.
     */
    static void openUpdateScreen(Activity activity, boolean fromApp) {
        if (fromApp) {
            activity.startActivity(MainActivity.relaunchIntent(activity));
        }
        String id = activity.getPackageName();
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + id))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + id))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException ignored) {
                // No store and no browser: nothing more to do, the app is already back.
            }
        }
    }
}
