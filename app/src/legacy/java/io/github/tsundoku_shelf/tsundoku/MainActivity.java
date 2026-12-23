package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Legacy launcher activity: shows the configured Tsundoku server in the bundled browser engine
 * (GeckoView), with one session. Without a server it opens the setup screen. The web app's
 * {@code intent://} links (bar colours, change server, check for updates), which the TWA variant
 * receives in ThemeSyncActivity and AppActionActivity, are intercepted here.
 *
 * Debug builds only: the string extra {@link #EXTRA_DEBUG_URL} loads a plain HTTP server on the
 * emulator's host instead of the stored one (for the CI emulator test).
 */
public class MainActivity extends Activity {
    private static final String TAG = "TsundokuLegacy";
    static final String EXTRA_DEBUG_URL = "debugUrl";
    private static final String DEBUG_HOST = "10.0.2.2";

    private static final String STATE_BASE = "base";
    private static final String STATE_URL = "url";
    private static final String STATE_SESSION = "session";
    /** Larger session states are not put into the instance state (binder transaction limit). */
    private static final int MAX_STATE_CHARS = 100_000;
    /** This many content process crashes within the window stop the automatic reload. */
    private static final int MAX_CRASHES = 3;
    private static final long CRASH_WINDOW_MS = 60_000;

    private View root;
    private ViewGroup content;
    private GeckoView geckoView;
    private View errorView;
    private Prompts prompts;
    private GeckoSession session;

    /** Server the session belongs to (https://host[:port], or the debug URL). */
    private String base;
    private String debugUrl;
    /** Last page on that server, and the URL of the page being shown (any origin). */
    private String lastUrl;
    private String currentUrl;
    private String failedUrl;
    private String title;
    private GeckoSession.SessionState sessionState;
    private boolean canGoBack;
    private boolean fullScreen;
    private boolean started;
    private boolean reopenOnStart;
    private final List<Long> crashes = new ArrayList<>();

    /** Normal launch of the app without the update prompt (used after our own screens close). */
    static Intent relaunchIntent(Context context) {
        return new Intent(context, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .putExtra(Updater.EXTRA_SKIP_PROMPT, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    // --- lifecycle -----------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        debugUrl = debugUrl(getIntent());
        base = debugUrl != null ? debugUrl : ServerStore.getBaseUrl(this);
        if (base == null) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        if (savedInstanceState == null && debugUrl == null && Updater.promptIfDue(this)) {
            finish();
            return;
        }
        setContentView(R.layout.activity_main);
        root = findViewById(R.id.legacy_root);
        content = findViewById(R.id.legacy_content);
        geckoView = findViewById(R.id.legacy_gecko);
        geckoView.coverUntilFirstPaint(Compat.color(this, R.color.tsundoku_bg));
        prompts = new Prompts(this);
        applyInsets();
        applySystemBars();
        // Predictive back (default with targetSdk 36) does not send the back key any more.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }

        // Restore after the activity or the process was recreated, else start on the intent's page.
        if (savedInstanceState != null && base.equals(savedInstanceState.getString(STATE_BASE))) {
            lastUrl = savedInstanceState.getString(STATE_URL);
            String state = savedInstanceState.getString(STATE_SESSION);
            if (state != null) {
                sessionState = GeckoSession.SessionState.fromString(state);
            }
        } else {
            Uri requested = getIntent().getData();
            if (requested != null && isOwn(requested)) {
                lastUrl = requested.toString();
            }
        }
        openSession();
        restorePage();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (geckoView == null) {
            return;
        }
        String debug = debugUrl(intent);
        if (debug != null) {
            debugUrl = debug;
        }
        String wanted = debugUrl != null ? debugUrl : ServerStore.getBaseUrl(this);
        if (wanted == null) {
            return;
        }
        Uri data = intent.getData();
        if (!wanted.equals(base)) {
            // Another server: a fresh session, so that "back" cannot return to the old one.
            base = wanted;
            lastUrl = null;
            sessionState = null;
            closeSession();
            applySystemBars();
            hideError();
            openSession();
            if (data != null && isOwn(data)) {
                lastUrl = data.toString();
            }
            restorePage();
        } else if (data != null && isOwn(data)) {
            hideError();
            if (session == null) {
                openSession();
            }
            session.loadUri(data.toString());
        } else {
            // A launcher start of the running app; the prompt opens on top of it.
            Updater.promptIfDue(this);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (reopenOnStart) {
            reopenOnStart = false;
            openSession();
            restorePage();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_BASE, base);
        outState.putString(STATE_URL, lastUrl);
        if (sessionState != null) {
            String state = sessionState.toString();
            if (state != null && state.length() <= MAX_STATE_CHARS) {
                outState.putString(STATE_SESSION, state);
            }
        }
    }

    @Override
    protected void onDestroy() {
        closeSession();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (geckoView == null) {
            return;
        }
        applySystemBars();
        content.setBackgroundColor(Compat.color(this, R.color.tsundoku_bg));
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && fullScreen) {
            applySystemBars();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == Prompts.REQUEST_FILE && prompts != null) {
            prompts.onFileResult(resultCode, data);
        }
    }

    /** Before Android 13, the back key arrives here (after that: the callback in onCreate). */
    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && event.isTracking() && !event.isCanceled()) {
            back();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void back() {
        if (fullScreen && session != null) {
            session.exitFullScreen();
        } else if (session != null && canGoBack) {
            hideError();
            session.goBack();
        } else {
            finish();
        }
    }

    // --- session -------------------------------------------------------------------------------

    private void openSession() {
        reopenOnStart = false;
        GeckoSessionSettings.Builder settings = new GeckoSessionSettings.Builder();
        settings.displayMode(GeckoSessionSettings.DISPLAY_MODE_STANDALONE);
        // The web app recognises the app by this token (there is no android-app:// referrer here).
        settings.userAgentOverride(GeckoSession.getDefaultUserAgent()
                + " TsundokuLegacy/" + BuildConfig.VERSION_NAME);
        session = new GeckoSession(settings.build());
        session.setNavigationDelegate(new Navigation());
        session.setProgressDelegate(new Progress());
        session.setContentDelegate(new Content());
        session.setPermissionDelegate(new Permissions());
        session.setPromptDelegate(prompts);
        canGoBack = false;
        session.open(Gecko.runtime(this));
        geckoView.setSession(session);
    }

    private void closeSession() {
        if (session == null) {
            return;
        }
        prompts.dismiss();
        geckoView.releaseSession();
        session.close();
        session = null;
        canGoBack = false;
        fullScreen = false;
    }

    /** Loads the saved history, else the last page, else the start page. */
    private void restorePage() {
        if (sessionState != null) {
            session.restoreState(sessionState);
        } else {
            session.loadUri(lastUrl != null ? lastUrl : base + "/");
        }
    }

    /** The content process crashed or was killed (memory): open a new session at the same place. */
    private void onContentGone(GeckoSession gone) {
        if (gone != session) {
            return;
        }
        Log.w(TAG, "content process gone");
        closeSession();
        applySystemBars();
        long now = SystemClock.elapsedRealtime();
        crashes.add(now);
        while (now - crashes.get(0) > CRASH_WINDOW_MS) {
            crashes.remove(0);
        }
        if (crashes.size() >= MAX_CRASHES) {
            // Give up reloading by itself; "Try again" starts without the saved history.
            crashes.clear();
            sessionState = null;
            failedUrl = base + "/";
            showError(R.string.legacy_error_crash);
        } else if (started) {
            openSession();
            restorePage();
        } else {
            reopenOnStart = true;
        }
    }

    // --- origin and links ----------------------------------------------------------------------

    /** The debug start URL of the intent; always null in release builds. */
    private static String debugUrl(Intent intent) {
        if (!BuildConfig.DEBUG || intent == null) {
            return null;
        }
        String url = intent.getStringExtra(EXTRA_DEBUG_URL);
        if (url == null) {
            return null;
        }
        Uri uri = Uri.parse(url);
        if (!"http".equals(uri.getScheme()) || !DEBUG_HOST.equals(uri.getHost())) {
            return null;
        }
        return "http://" + uri.getEncodedAuthority();
    }

    /** True for a page of the server the app is connected to. */
    private boolean isOwn(Uri uri) {
        if (uri == null) {
            return false;
        }
        if (BuildConfig.DEBUG && debugUrl != null) {
            Uri debug = Uri.parse(debugUrl);
            return "http".equals(uri.getScheme())
                    && debug.getEncodedAuthority().equals(uri.getEncodedAuthority());
        }
        return ServerStore.sameOriginOrNull(this, uri) != null;
    }

    private boolean isOwn(String url) {
        return url != null && isOwn(Uri.parse(url));
    }

    /** Like {@link #isOwn(Uri)}, also for blob: URLs created by such a page. */
    private boolean isOwnOrOwnBlob(String url) {
        return url != null && isOwn(url.startsWith("blob:") ? url.substring(5) : url);
    }

    /**
     * {@code intent://bar?...}, {@code intent://app/server} and {@code intent://app/update} (with
     * scheme=tsundoku), or the same as tsundoku:// URLs. Only from pages of the server, and never
     * handed to another app.
     */
    private void handleAppLink(Uri uri, String triggerUri) {
        if (!isOwn(triggerUri) || !uri.isHierarchical()) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "app link ignored, from " + triggerUri);
            }
            return;
        }
        if ("intent".equalsIgnoreCase(uri.getScheme())) {
            String fragment = uri.getEncodedFragment();
            if (fragment == null || !fragment.startsWith("Intent;")
                    || !fragment.contains(";scheme=tsundoku;")) {
                return;
            }
        }
        String path = uri.getPath();
        if (path != null && path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if ("bar".equals(uri.getHost())) {
            Integer light = ServerStore.parseHexColor(uri.getQueryParameter("light"));
            Integer dark = ServerStore.parseHexColor(uri.getQueryParameter("dark"));
            if (light != null && dark != null) {
                ServerStore.setBarColors(this, light, dark);
                applySystemBars();
            }
        } else if ("app".equals(uri.getHost()) && "/server".equals(path)) {
            openSetup();
        } else if ("app".equals(uri.getHost()) && "/update".equals(path)) {
            Updater.openUpdateScreen(this, true);
        }
    }

    private void openSetup() {
        startActivity(new Intent(this, SetupActivity.class)
                .putExtra(SetupActivity.EXTRA_FROM_APP, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    /** New windows and mail links leave the app (https and mailto only). */
    private void openExternal(String url) {
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("mailto")) {
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri.normalizeScheme())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.legacy_no_app, Toast.LENGTH_LONG).show();
        }
    }

    private final class Navigation implements GeckoSession.NavigationDelegate {
        @Override
        public GeckoResult<AllowOrDeny> onLoadRequest(@NonNull GeckoSession s,
                @NonNull LoadRequest request) {
            Uri uri = Uri.parse(request.uri);
            String scheme = uri.getScheme() == null
                    ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            boolean allow = false;
            if (scheme.equals("intent") || scheme.equals("tsundoku")) {
                handleAppLink(uri, request.triggerUri);
            } else if (request.target == TARGET_WINDOW_NEW || scheme.equals("mailto")) {
                openExternal(request.uri);
            } else {
                // Any https origin in this window (OpenID Connect sign-in leaves the server and
                // comes back); no plain http, file:, content:, javascript: and the like.
                allow = scheme.equals("https")
                        || request.uri.equals("about:blank")
                        || isOwnOrOwnBlob(request.uri);
            }
            return GeckoResult.fromValue(allow ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
        }

        @Override
        public GeckoResult<GeckoSession> onNewSession(@NonNull GeckoSession s,
                @NonNull String uri) {
            openExternal(uri);
            return null;
        }

        @Override
        public void onCanGoBack(@NonNull GeckoSession s, boolean value) {
            if (s == session) {
                canGoBack = value;
            }
        }

        @Override
        public GeckoResult<String> onLoadError(@NonNull GeckoSession s, @Nullable String uri,
                @NonNull WebRequestError error) {
            if (s == session) {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "load error category=" + error.category + " code=" + error.code
                            + " url=" + uri);
                }
                failedUrl = uri;
                showError(error.category == WebRequestError.ERROR_CATEGORY_SECURITY
                        ? R.string.legacy_error_tls : R.string.legacy_error_network);
            }
            return null;
        }
    }

    private final class Progress implements GeckoSession.ProgressDelegate {
        @Override
        public void onPageStart(@NonNull GeckoSession s, @NonNull String url) {
            if (s != session) {
                return;
            }
            currentUrl = url;
            if (isOwn(url)) {
                lastUrl = url;
            }
        }

        @Override
        public void onPageStop(@NonNull GeckoSession s, boolean success) {
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "page stop success=" + success + " url=" + currentUrl
                        + " title=" + title);
            }
        }

        @Override
        public void onSessionStateChange(@NonNull GeckoSession s,
                @NonNull GeckoSession.SessionState state) {
            // Not while on a foreign page (sign-in): restoring goes to the last page of the server.
            if (s == session && isOwn(currentUrl)) {
                sessionState = state;
            }
        }
    }

    private final class Content implements GeckoSession.ContentDelegate {
        @Override
        public void onTitleChange(@NonNull GeckoSession s, @Nullable String value) {
            title = value;
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "title=" + value);
            }
        }

        @Override
        public void onFirstContentfulPaint(@NonNull GeckoSession s) {
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "first contentful paint url=" + currentUrl);
            }
        }

        @Override
        public void onFullScreen(@NonNull GeckoSession s, boolean value) {
            if (s == session) {
                fullScreen = value;
                applySystemBars();
            }
        }

        @Override
        public void onCrash(@NonNull GeckoSession s) {
            onContentGone(s);
        }

        @Override
        public void onKill(@NonNull GeckoSession s) {
            onContentGone(s);
        }

        @Override
        public void onExternalResponse(@NonNull GeckoSession s, @NonNull WebResponse response) {
            if (isOwnOrOwnBlob(response.uri)) {
                Downloads.save(MainActivity.this, response);
            } else if (response.body != null) {
                try {
                    response.body.close();
                } catch (IOException ignored) {
                    // The download is refused anyway.
                }
            }
        }
    }

    private final class Permissions implements GeckoSession.PermissionDelegate {
        @Override
        public GeckoResult<Integer> onContentPermissionRequest(@NonNull GeckoSession s,
                @NonNull ContentPermission permission) {
            boolean allow = isOwn(permission.uri)
                    && (permission.permission == PERMISSION_PERSISTENT_STORAGE
                    || permission.permission == PERMISSION_AUTOPLAY_INAUDIBLE);
            return GeckoResult.fromValue(
                    allow ? ContentPermission.VALUE_ALLOW : ContentPermission.VALUE_DENY);
        }

        @Override
        public void onAndroidPermissionsRequest(@NonNull GeckoSession s,
                @Nullable String[] permissions, @NonNull Callback callback) {
            callback.reject();
        }
    }

    // --- error view ----------------------------------------------------------------------------

    private void showError(int messageRes) {
        hideError();
        // Inflated on demand, so that it follows the current light or dark mode.
        errorView = LayoutInflater.from(this).inflate(R.layout.view_load_error, content, false);
        ((TextView) errorView.findViewById(R.id.load_error_message)).setText(messageRes);
        errorView.findViewById(R.id.load_error_retry).setOnClickListener(v -> {
            hideError();
            if (session == null) {
                openSession();
            }
            session.loadUri(failedUrl != null ? failedUrl : base + "/");
        });
        errorView.findViewById(R.id.load_error_server).setOnClickListener(v -> openSetup());
        content.addView(errorView);
    }

    private void hideError() {
        if (errorView != null) {
            content.removeView(errorView);
            errorView = null;
        }
    }

    // --- system bars ---------------------------------------------------------------------------

    /** targetSdk 36 draws edge-to-edge on new Android versions: keep the page clear of the bars. */
    @SuppressWarnings("deprecation")
    private void applyInsets() {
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
     * Colours status and navigation bar as reported by the web app (else the app's background), and
     * hides them while the page is fullscreen. Android before 6 (status bar) and 8 (navigation bar)
     * only has white icons, so light colours become black there.
     */
    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int[] stored = debugUrl == null ? ServerStore.getBarColors(this) : null;
        int color = stored != null ? stored[night ? 1 : 0] : Compat.color(this, R.color.tsundoku_bg);
        boolean light = Color.red(color) * 299 + Color.green(color) * 587
                + Color.blue(color) * 114 > 128_000;
        boolean darkStatusIcons = light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
        boolean darkNavigationIcons = light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;

        root.setBackgroundColor(color);
        Window window = getWindow();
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
