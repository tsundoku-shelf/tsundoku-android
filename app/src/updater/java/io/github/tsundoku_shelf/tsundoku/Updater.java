package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Built-in update check for the APKs from GitHub Releases (github, legacy). The Google Play build has a no-op
 * class with the same name (src/play), so MainActivity can call it in both flavors.
 */
final class Updater {
    static final String EXTRA_SKIP_PROMPT = "io.github.tsundoku_shelf.tsundoku.SKIP_UPDATE_PROMPT";

    private static final String PREFS = "updater";
    private static final String KEY_LAST_CHECK = "last_check";
    private static final String KEY_CODE = "version_code";
    private static final String KEY_NAME = "version_name";
    private static final String KEY_APK_URL = "apk_url";
    private static final String KEY_SUMS_URL = "sums_url";
    private static final String KEY_APK_NAME = "apk_name";
    private static final String KEY_CHANGELOG = "changelog";
    private static final String KEY_SKIP_CODE = "skip_code";
    private static final String KEY_SKIP_UNTIL = "skip_until";

    private static final long CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000;
    private static final long SKIP_MS = 7L * 24 * 60 * 60 * 1000;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private Updater() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Non-blocking: refreshes the stored latest version at most once per 24 hours. */
    static void checkInBackground(Context context) {
        final Context app = context.getApplicationContext();
        long last = prefs(app).getLong(KEY_LAST_CHECK, 0);
        long now = System.currentTimeMillis();
        if (last <= now && now - last < CHECK_INTERVAL_MS) {
            return;
        }
        EXECUTOR.execute(() -> {
            try {
                checkNow(app);
            } catch (UpdateClient.UpdateException | RuntimeException ignored) {
                // Silent for the automatic check; the next launch tries again.
            }
        });
    }

    /** Blocking network check that stores the result. Call from a background thread. */
    static UpdateClient.Release checkNow(Context context) throws UpdateClient.UpdateException {
        UpdateClient.Release r = UpdateClient.fetchLatest(context);
        prefs(context).edit()
                .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                .putInt(KEY_CODE, r.versionCode)
                .putString(KEY_NAME, r.versionName)
                .putString(KEY_APK_NAME, r.apkName)
                .putString(KEY_APK_URL, r.apkUrl)
                .putString(KEY_SUMS_URL, r.sumsUrl)
                .putString(KEY_CHANGELOG, r.changelog)
                .apply();
        return r;
    }

    /** The stored release if it is newer than the installed app, else null. */
    static UpdateClient.Release newerKnownRelease(Context context) {
        SharedPreferences p = prefs(context);
        int code = p.getInt(KEY_CODE, 0);
        String name = p.getString(KEY_NAME, null);
        String apkName = p.getString(KEY_APK_NAME, null);
        String apkUrl = p.getString(KEY_APK_URL, null);
        String sumsUrl = p.getString(KEY_SUMS_URL, null);
        if (code <= BuildConfig.VERSION_CODE || name == null || apkName == null
                || apkUrl == null || sumsUrl == null) {
            return null;
        }
        return new UpdateClient.Release(name, code, apkName, apkUrl, sumsUrl,
                p.getString(KEY_CHANGELOG, ""));
    }

    /** "Later": do not ask again for this version for 7 days. */
    static void postpone(Context context, int versionCode) {
        prefs(context).edit()
                .putInt(KEY_SKIP_CODE, versionCode)
                .putLong(KEY_SKIP_UNTIL, System.currentTimeMillis() + SKIP_MS)
                .apply();
    }

    private static boolean isPostponed(Context context, int versionCode) {
        SharedPreferences p = prefs(context);
        long until = p.getLong(KEY_SKIP_UNTIL, 0);
        long now = System.currentTimeMillis();
        return p.getInt(KEY_SKIP_CODE, 0) == versionCode && now < until && until - now <= SKIP_MS;
    }

    /**
     * Opens the update screen in "check now" mode. With {@code fromApp} it replaces the app's
     * screens, and closing it relaunches the app; else it opens on top of them.
     */
    static void openUpdateScreen(Activity activity, boolean fromApp) {
        Intent intent = new Intent(activity, UpdateActivity.class)
                .putExtra(UpdateActivity.EXTRA_FROM_APP, fromApp);
        if (fromApp) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        activity.startActivity(intent);
    }

    /**
     * Called from MainActivity on a normal launcher start. Starts the update prompt and returns
     * true when a newer version is known and was not postponed; the caller then finishes itself.
     */
    static boolean promptIfDue(Activity activity) {
        checkInBackground(activity);
        Intent launch = activity.getIntent();
        if (launch == null || !Intent.ACTION_MAIN.equals(launch.getAction())
                || launch.getData() != null || launch.getBooleanExtra(EXTRA_SKIP_PROMPT, false)) {
            return false;
        }
        UpdateClient.Release r = newerKnownRelease(activity);
        if (r == null || isPostponed(activity, r.versionCode)) {
            return false;
        }
        activity.startActivity(new Intent(activity, UpdateActivity.class)
                .putExtra(UpdateActivity.EXTRA_FROM_LAUNCH, true));
        return true;
    }
}
