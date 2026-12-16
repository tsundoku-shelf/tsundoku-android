package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Context;

/** Google Play build: updates come through Play, so the built-in updater does nothing. */
final class Updater {
    private Updater() {}

    static void checkInBackground(Context context) {}

    static boolean promptIfDue(Activity activity) {
        return false;
    }
}
