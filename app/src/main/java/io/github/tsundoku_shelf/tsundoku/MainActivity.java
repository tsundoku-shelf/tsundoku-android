package io.github.tsundoku_shelf.tsundoku;

import android.content.Intent;
import android.net.Uri;

import com.google.androidbrowserhelper.trusted.LauncherActivity;

/**
 * Launcher entry point. Opens the configured Tsundoku server as a Trusted Web Activity, or the
 * setup screen when no server has been chosen yet.
 *
 * LauncherActivity finishes itself once Chrome has taken over, so pressing back in the TWA
 * leaves the app instead of returning here (or to the setup screen).
 */
public class MainActivity extends LauncherActivity {

    @Override
    protected boolean shouldLaunchImmediately() {
        if (ServerStore.getLaunchUrl(this) == null) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return false;
        }
        return true;
    }

    @Override
    protected Uri getLaunchingUrl() {
        String url = ServerStore.getLaunchUrl(this);
        // shouldLaunchImmediately() guarantees a stored URL; fall back to the manifest value anyway.
        return Uri.parse(url != null ? url : getMetadata().defaultUrl);
    }

    @Override
    protected Uri getUrlForIntent(Intent intent) {
        // The app has no deep-link filters; never let an intent choose the URL. SetupActivity sets
        // intent data only so that a running TWA is navigated to a newly chosen server.
        return null;
    }
}
