package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.view.WindowManager.LayoutParams;

import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.browser.trusted.TrustedWebActivityDisplayMode;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;

import com.google.androidbrowserhelper.trusted.LauncherActivity;
import com.google.androidbrowserhelper.trusted.TwaLauncher;
import com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy;

import java.util.regex.Pattern;

/**
 * Launcher entry point. Opens the configured Tsundoku server as a Trusted Web Activity, or the
 * setup screen when no server has been chosen yet.
 *
 * LauncherActivity finishes itself once Chrome has taken over, so pressing back in the TWA
 * leaves the app instead of returning here (or to the setup screen).
 */
public class MainActivity extends LauncherActivity {
    private static final Pattern HEX = Pattern.compile("^[0-9a-fA-F]{6}$");

    /** Normal launch of the app without the update prompt (used after our own screens close). */
    static Intent relaunchIntent(Context context) {
        return new Intent(context, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .putExtra(Updater.EXTRA_SKIP_PROMPT, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Override
    protected boolean shouldLaunchImmediately() {
        if (ServerStore.getLaunchUrl(this) == null) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return false;
        }
        // GitHub APK only (no-op in the Play flavor): checks for updates at most once a day and
        // shows the update prompt before the TWA when a newer version is known.
        if (Updater.promptIfDue(this)) {
            finish();
            return false;
        }
        return true;
    }

    @Override
    protected Uri getLaunchingUrl() {
        Uri intentUrl = getUrlForIntent(getIntent());
        if (intentUrl != null) {
            return intentUrl;
        }
        String url = ServerStore.getLaunchUrl(this);
        // shouldLaunchImmediately() guarantees a stored URL; fall back to the manifest value anyway.
        return Uri.parse(url != null ? url : getMetadata().defaultUrl);
    }

    /**
     * Intent data (set by SetupActivity and ThemeSyncActivity) is only used when it is an https URL
     * on the stored server; anything else is ignored and the stored launch URL is used.
     */
    @Override
    protected Uri getUrlForIntent(Intent intent) {
        return ServerStore.sameOriginOrNull(this, intent.getData());
    }

    /**
     * The default check compares against the manifest DEFAULT_URL placeholder (https://localhost/),
     * which would reject the user's server; trust exactly the stored server's origin instead.
     */
    @Override
    protected boolean isTrustedIntentUrl(Uri uri) {
        return ServerStore.sameOriginOrNull(this, uri) != null;
    }

    /**
     * Tsundoku has its own themes and light/dark modes, independent of the phone's dark mode, and
     * Chrome ignores the page's theme-color for TWA system bars. The web app reports its bar colours
     * (see ThemeSyncActivity); they are applied here to status bar, navigation bar and divider, with
     * separate light and dark variants that Chrome picks by the phone's mode. Without stored colours
     * the manifest defaults (Paper, following the phone) apply.
     */
    @Override
    protected TwaLauncher createTwaLauncher() {
        final int[] colors = ServerStore.getBarColors(this);
        return new TwaLauncher(this, null, (Integer) getTaskId()) {
            @Override
            public void launch(TrustedWebActivityIntentBuilder twaBuilder,
                    CustomTabsCallback customTabsCallback,
                    SplashScreenStrategy splashScreenStrategy,
                    Runnable completionCallback,
                    FallbackStrategy fallbackStrategy) {
                if (BuildConfig.BAR_EXPERIMENTS) {
                    applyExperiment(twaBuilder, colors);
                } else if (colors != null) {
                    applySchemeColors(twaBuilder, colors[0], colors[1]);
                }
                super.launch(twaBuilder, customTabsCallback, splashScreenStrategy,
                        completionCallback, fallbackStrategy);
            }
        };
    }

    private static void applySchemeColors(TrustedWebActivityIntentBuilder twaBuilder,
            int lightColor, int darkColor) {
        CustomTabColorSchemeParams light = schemeParams(lightColor);
        CustomTabColorSchemeParams dark = schemeParams(darkColor);
        twaBuilder.setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM)
                .setDefaultColorSchemeParams(light)
                .setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_LIGHT, light)
                .setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_DARK, dark);
    }

    /**
     * Test builds only (BuildConfig.BAR_EXPERIMENTS): the launching intent's extras select how bar
     * colours are passed to the browser, e.g. {@code --es barmode builder --es light FF0000 --es
     * dark FF0000}. barmode: scheme (default), builder, both, immersive, none. light/dark (RRGGBB)
     * override the stored colours for this launch.
     */
    private void applyExperiment(TrustedWebActivityIntentBuilder twaBuilder, int[] stored) {
        Intent intent = getIntent();
        String mode = intent == null ? null : intent.getStringExtra("barmode");
        if (mode == null) {
            mode = "scheme";
        }
        int[] colors = stored;
        String lightHex = intent == null ? null : intent.getStringExtra("light");
        String darkHex = intent == null ? null : intent.getStringExtra("dark");
        if (lightHex != null && darkHex != null
                && HEX.matcher(lightHex).matches() && HEX.matcher(darkHex).matches()) {
            colors = new int[] {
                    0xFF000000 | Integer.parseInt(lightHex, 16),
                    0xFF000000 | Integer.parseInt(darkHex, 16)
            };
        }
        Log.i("TsundokuBar", "mode=" + mode + " light="
                + (colors == null ? "none" : String.format("%08X", colors[0])) + " dark="
                + (colors == null ? "none" : String.format("%08X", colors[1])));

        switch (mode) {
            case "immersive":
                twaBuilder.setDisplayMode(new TrustedWebActivityDisplayMode.ImmersiveMode(false,
                        LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT));
                break;
            case "builder":
            case "both":
                if (colors != null) {
                    if (mode.equals("both")) {
                        applySchemeColors(twaBuilder, colors[0], colors[1]);
                    }
                    twaBuilder.setToolbarColor(colors[0])
                            .setNavigationBarColor(colors[0])
                            .setNavigationBarDividerColor(colors[0]);
                }
                break;
            case "none":
                break;
            default:
                if (colors != null) {
                    applySchemeColors(twaBuilder, colors[0], colors[1]);
                }
                break;
        }
    }

    private static CustomTabColorSchemeParams schemeParams(int color) {
        return new CustomTabColorSchemeParams.Builder()
                .setToolbarColor(color)
                .setNavigationBarColor(color)
                .setNavigationBarDividerColor(color)
                .build();
    }
}
