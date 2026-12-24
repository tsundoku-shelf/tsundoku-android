package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** Window insets and system bar colours of the activity that shows the web app. */
final class SystemBars {
    private SystemBars() {}

    /** True while the phone is in dark mode. */
    static boolean isNight(Context context) {
        return (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** targetSdk 36 draws edge-to-edge on new Android versions: keep the page clear of the bars. */
    @SuppressWarnings("deprecation")
    static void applyInsets(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        root.requestApplyInsets();
    }

    /**
     * Colours status and navigation bar (and {@code root}, which shows behind them when drawn edge
     * to edge) and hides them while the page is fullscreen. Android before 6 (status bar) and 8
     * (navigation bar) only has white icons, so light colours become black there.
     */
    @SuppressWarnings("deprecation")
    static void apply(Activity activity, View root, int color, boolean fullScreen) {
        boolean light = Color.red(color) * 299 + Color.green(color) * 587
                + Color.blue(color) * 114 > 128_000;
        boolean darkStatusIcons = light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
        boolean darkNavigationIcons = light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;

        root.setBackgroundColor(color);
        Window window = activity.getWindow();
        window.setStatusBarColor(!light || darkStatusIcons ? color : Color.BLACK);
        window.setNavigationBarColor(!light || darkNavigationIcons ? color : Color.BLACK);
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller == null) {
                return;
            }
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance(light ? mask : 0, mask);
            if (fullScreen) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            } else {
                controller.show(WindowInsets.Type.systemBars());
            }
            return;
        }
        int flags = 0;
        if (darkStatusIcons) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (darkNavigationIcons) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        if (fullScreen) {
            flags |= View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        }
        decor.setSystemUiVisibility(flags);
    }
}
