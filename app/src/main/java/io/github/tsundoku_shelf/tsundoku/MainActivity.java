package io.github.tsundoku_shelf.tsundoku;

import android.content.Intent;
import android.net.Uri;

import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;

import com.google.androidbrowserhelper.trusted.LauncherActivity;
import com.google.androidbrowserhelper.trusted.TwaLauncher;
import com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy;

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

    /**
     * Tsundoku has its own light/dark modes and themes, independent of the phone's dark mode.
     * Fixed bar colours from the manifest would follow the phone instead, so they are dropped
     * here and Chrome colours the system bars from the page's theme-color.
     */
    @Override
    protected TwaLauncher createTwaLauncher() {
        return new TwaLauncher(this, null, (Integer) getTaskId()) {
            @Override
            public void launch(TrustedWebActivityIntentBuilder twaBuilder,
                    CustomTabsCallback customTabsCallback,
                    SplashScreenStrategy splashScreenStrategy,
                    Runnable completionCallback,
                    FallbackStrategy fallbackStrategy) {
                CustomTabColorSchemeParams none = new CustomTabColorSchemeParams.Builder().build();
                twaBuilder.setDefaultColorSchemeParams(none)
                        .setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_DARK, none)
                        .setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_LIGHT, none);
                super.launch(twaBuilder, customTabsCallback, splashScreenStrategy,
                        completionCallback, fallbackStrategy);
            }
        };
    }
}
