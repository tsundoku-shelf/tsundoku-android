package io.github.tsundoku_shelf.tsundoku;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerController;
import android.webkit.ServiceWorkerWebSettings;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Launcher activity (github, play): shows the configured Tsundoku server in Android System WebView.
 * Without a server it opens the setup screen. The status and navigation bar follow the page's
 * {@code theme-color}, reported by the script {@code assets/app-bridge.js}; the web app's
 * {@code intent://} links (change server, check for updates, and the bar colours of older servers)
 * are intercepted here. While the page asks for it (the reader), the screen is kept on.
 *
 * Debug builds only: the string extra {@link #EXTRA_DEBUG_URL} loads a plain HTTP server on the
 * emulator's host (or localhost, see {@code adb reverse}) instead of the stored one (for the CI
 * emulator test).
 */
public class MainActivity extends Activity {
    private static final String TAG = "TsundokuWebView";
    static final String EXTRA_DEBUG_URL = "debugUrl";
    private static final String DEBUG_HOST = "10.0.2.2";
    /** A secure context for the page without TLS. */
    private static final String DEBUG_LOCALHOST = "localhost";
    /** Name of the object through which the page's script talks to the app. */
    private static final String BRIDGE_NAME = "TsundokuApp";
    private static final String BRIDGE_SCRIPT = "app-bridge.js";
    private static final int REQUEST_FILE = 1;

    private static final String STATE_BASE = "base";
    private static final String STATE_URL = "url";
    private static final String STATE_WEB = "web";
    /** Larger web view states are not put into the instance state (binder transaction limit). */
    private static final int MAX_STATE_BYTES = 200_000;
    /** This many renderer crashes within the window stop the automatic reload. */
    private static final int MAX_CRASHES = 3;
    private static final long CRASH_WINDOW_MS = 60_000;
    /** Time the page gets to react to a change of the phone's light/dark mode. */
    private static final int BAR_REPORT_DELAY_MS = 500;
    /** Longest message accepted from the page: a 1 MB download as base64, plus some. */
    private static final int MAX_MESSAGE_CHARS = 1_500_000;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private View root;
    private ViewGroup content;
    private WebView webView;
    /** Throwaway web view that only catches the address of a new window. */
    private WebView popup;
    private View errorView;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private ValueCallback<Uri[]> fileCallback;

    /** Server the web view belongs to (https://host[:port], or the debug URL). */
    private String base;
    private String debugUrl;
    /** Last page on that server, the main page being loaded and the page that failed. */
    private String lastUrl;
    private String loadingUrl;
    private String failedUrl;
    /** Main frame URL that was not loaded on purpose: its load errors are no errors. */
    private String blockedUrl;
    private String title;
    private Bundle webState;
    /** The page's theme colour, or null until it reported one. */
    private Integer pageColor;
    /** True when the page's script can talk to the app. */
    private boolean bridge;
    private boolean loadFailed;
    private boolean started;
    private boolean reopenOnStart;
    /** blob: URLs the app asked the page to send. */
    private final Set<String> wantedBlobs = new HashSet<>();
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            // App 1.x (a Trusted Web Activity) left a "Site settings" shortcut that opens nothing now.
            getSystemService(ShortcutManager.class).removeAllDynamicShortcuts();
        }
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
        setContentView(R.layout.activity_webview);
        root = findViewById(R.id.webview_root);
        content = findViewById(R.id.webview_content);
        setUpWindow();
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
            webState = savedInstanceState.getBundle(STATE_WEB);
        } else {
            Uri requested = getIntent().getData();
            if (requested != null && isOwn(requested)) {
                lastUrl = requested.toString();
            }
        }
        if (openWebView()) {
            restorePage();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (root == null) {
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
            // Another server: a fresh web view, so that "back" cannot return to the old one.
            base = wanted;
            lastUrl = null;
            webState = null;
            pageColor = null;
            closeWebView();
            applySystemBars();
            hideError();
            if (data != null && isOwn(data)) {
                lastUrl = data.toString();
            }
            if (openWebView()) {
                restorePage();
            }
        } else if (data != null && isOwn(data)) {
            hideError();
            if (webView != null || openWebView()) {
                load(data.toString());
            }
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
            if (openWebView()) {
                restorePage();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
            CookieManager.getInstance().flush();
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        started = false;
        if (webView != null) {
            CookieManager.getInstance().flush();
        }
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_BASE, base);
        outState.putString(STATE_URL, lastUrl);
        // Not while on a foreign page (sign-in): restoring goes to the last page of the server.
        if (webView != null && isOwn(webView.getUrl())) {
            Bundle state = new Bundle();
            if (webView.saveState(state) != null && size(state) <= MAX_STATE_BYTES) {
                outState.putBundle(STATE_WEB, state);
            }
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        closeWebView();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (root == null) {
            return;
        }
        // The web view takes prefers-color-scheme from the theme's isLightTheme, and a theme does not
        // follow a configuration change that the activity handles itself: resolve it again.
        getTheme().applyStyle(R.style.Theme_Tsundoku, true);
        content.setBackgroundColor(Compat.color(this, R.color.tsundoku_bg));
        if (webView != null) {
            webView.setBackgroundColor(Compat.color(this, R.color.tsundoku_bg));
            webView.dispatchConfigurationChanged(newConfig);
            // Store the page's colour for the new mode, also when it did not change.
            handler.postDelayed(this::requestBarColor, BAR_REPORT_DELAY_MS);
        }
        applySystemBars();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && fullscreenView != null) {
            applySystemBars();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_FILE) {
            return;
        }
        List<Uri> picked = new ArrayList<>();
        if (resultCode == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    addContent(picked, clip.getItemAt(i).getUri());
                }
            } else {
                addContent(picked, data.getData());
            }
        }
        finishFileChooser(picked.isEmpty() ? null : picked.toArray(new Uri[0]));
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
        if (fullscreenView != null) {
            leaveFullscreen();
        } else if (webView != null && webView.canGoBack()) {
            hideError();
            webView.goBack();
        } else {
            finish();
        }
    }

    // --- web view ------------------------------------------------------------------------------

    /** Creates the web view; shows an explanation and returns false when the device has none. */
    private boolean openWebView() {
        reopenOnStart = false;
        WebView view = null;
        try {
            view = new WebView(this);
            configure(view);
        } catch (RuntimeException | LinkageError e) { // No WebView provider, or it is being updated.
            Log.e(TAG, "no web view", e);
            if (view != null) {
                view.destroy();
            }
            showError(R.string.webview_missing);
            return false;
        }
        webView = view;
        content.addView(view, 0, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return true;
    }

    @SuppressLint("SetJavaScriptEnabled") // The app shows the user's own web app.
    @SuppressWarnings("deprecation")
    private void configure(WebView view) {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        view.setBackgroundColor(Compat.color(this, R.color.tsundoku_bg));
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(true);
        settings.setUseWideViewPort(true);
        // Pinch zoom like in Chrome, without the old zoom buttons.
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setUserAgentString(settings.getUserAgentString()
                + " TsundokuAndroid/" + BuildConfig.VERSION_NAME);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            // Passkeys; the server vouches for the app in /.well-known/assetlinks.json.
            WebSettingsCompat.setWebAuthenticationSupport(settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP);
        }
        ServiceWorkerWebSettings workers =
                ServiceWorkerController.getInstance().getServiceWorkerWebSettings();
        workers.setAllowFileAccess(false);
        workers.setAllowContentAccess(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);

        view.setWebViewClient(new Navigation());
        view.setWebChromeClient(new Chrome());
        view.setDownloadListener((url, userAgent, disposition, mimeType, length) ->
                download(url, userAgent, disposition, mimeType));
        addBridge(view);
    }

    /**
     * Connects the page's script with the app, for pages of the server only. Old web views cannot:
     * then the bar colours come from intent://bar links and blob downloads fail.
     */
    private void addBridge(WebView view) {
        bridge = false;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Log.w(TAG, "no page script: not supported by this web view");
            return;
        }
        Set<String> origins = Collections.singleton(base);
        try {
            WebViewCompat.addWebMessageListener(view, BRIDGE_NAME, origins,
                    (v, message, sourceOrigin, isMainFrame, reply) -> {
                        if (v == webView && isMainFrame && isOwn(sourceOrigin)) {
                            onMessage(message);
                        } else if (BuildConfig.DEBUG) {
                            Log.w(TAG, "message ignored, from " + sourceOrigin + " main="
                                    + isMainFrame + " current=" + (v == webView));
                        }
                    });
            WebViewCompat.addDocumentStartJavaScript(view, asset(BRIDGE_SCRIPT), origins);
            bridge = true;
        } catch (IOException | IllegalArgumentException e) {
            Log.w(TAG, "no page script", e);
        }
    }

    private String asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void closeWebView() {
        finishFileChooser(null);
        leaveFullscreen();
        closePopup();
        wantedBlobs.clear();
        bridge = false;
        keepScreenOn(false);
        if (webView == null) {
            return;
        }
        content.removeView(webView);
        webView.destroy();
        webView = null;
    }

    /** Loads the saved history, else the last page, else the start page. */
    private void restorePage() {
        Bundle state = webState;
        webState = null;
        if (state != null && webView.restoreState(state) != null) {
            loadingUrl = lastUrl;
        } else {
            load(lastUrl != null ? lastUrl : base + "/");
        }
    }

    private void load(String url) {
        loadingUrl = url;
        blockedUrl = null;
        loadFailed = false;
        webView.loadUrl(url);
    }

    /** The renderer crashed or was killed (memory): open a new web view at the same place. */
    private void onRendererGone() {
        Log.w(TAG, "renderer gone");
        closeWebView();
        applySystemBars();
        long now = SystemClock.elapsedRealtime();
        crashes.add(now);
        while (now - crashes.get(0) > CRASH_WINDOW_MS) {
            crashes.remove(0);
        }
        if (crashes.size() >= MAX_CRASHES) {
            // Give up reloading by itself; "Try again" starts on the start page.
            crashes.clear();
            webState = null;
            lastUrl = null;
            failedUrl = base + "/";
            showError(R.string.load_error_crash);
        } else if (started) {
            if (openWebView()) {
                restorePage();
            }
        } else {
            reopenOnStart = true;
        }
    }

    private static int size(Bundle bundle) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(bundle);
            return parcel.dataSize();
        } finally {
            parcel.recycle();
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
        String host = uri.getHost();
        if (!"http".equals(uri.getScheme())
                || !(DEBUG_HOST.equals(host) || DEBUG_LOCALHOST.equals(host))) {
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
     * A link of the web app to the app (see {@link AppLinks}). Only from pages of the server, and
     * never handed to another app.
     */
    private void handleAppLink(Uri uri, String pageUrl) {
        if (!isOwn(pageUrl) || !uri.isHierarchical()) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "app link ignored, from " + pageUrl);
            }
            return;
        }
        AppLinks.Link link = AppLinks.parse(uri);
        if (link == null) {
            return;
        }
        if (link.action == AppLinks.Action.BAR) {
            // Older servers only. With the page's script, its theme colour is what counts.
            if (!bridge) {
                ServerStore.setBarColors(this, link.light, link.dark);
                applySystemBars();
            }
        } else if (link.action == AppLinks.Action.SERVER) {
            openSetup();
        } else if (link.action == AppLinks.Action.UPDATE) {
            // On top of the page: closing the screen returns to it.
            Updater.openUpdateScreen(this, false);
        }
    }

    private void openSetup() {
        startActivity(new Intent(this, SetupActivity.class)
                .putExtra(SetupActivity.EXTRA_FROM_APP, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private final class Navigation extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (view != webView) {
                return true;
            }
            Uri uri = request.getUrl();
            String url = uri.toString();
            String scheme = uri.getScheme() == null
                    ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            boolean mainFrame = request.isForMainFrame();
            if (scheme.equals("intent") || scheme.equals("tsundoku")) {
                if (mainFrame) {
                    blockedUrl = url;
                    handleAppLink(uri, view.getUrl());
                }
                return true;
            }
            if (scheme.equals("mailto")) {
                if (mainFrame || request.hasGesture()) {
                    ExternalLinks.open(MainActivity.this, url);
                }
                return true;
            }
            if (!mainFrame) {
                // Frames (the book reader uses blob: ones) stay as they are, except local content.
                return scheme.equals("file") || scheme.equals("content")
                        || scheme.equals("javascript");
            }
            // Any https origin in this window (OpenID Connect sign-in leaves the server and comes
            // back); no plain http, file:, content:, javascript: and the like.
            boolean allow = scheme.equals("https") || url.equals("about:blank")
                    || isOwnOrOwnBlob(url);
            if (allow) {
                loadingUrl = url;
                loadFailed = false;
            } else {
                blockedUrl = url;
            }
            return !allow;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (view != webView) {
                return;
            }
            loadingUrl = url;
            loadFailed = false;
            // A new document (not called for pushState): the page that asked is gone.
            keepScreenOn(false);
            if (isOwn(url)) {
                lastUrl = url;
            }
        }

        /** Also called when the web app changes the address without loading a page. */
        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            if (view == webView && isOwn(url)) {
                lastUrl = url;
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (view == webView) {
                requestBarColor(); // The page reports by itself; this only makes sure.
            }
            if (BuildConfig.DEBUG && view == webView) {
                Log.i(TAG, "page stop success=" + !loadFailed + " url=" + url + " title=" + title);
                view.evaluateJavascript("typeof window.TsundokuApp+' '+typeof window.tsundokuAppReport"
                                + "+' '+document.readyState"
                                + "+' '+(document.querySelector('meta[name=\"theme-color\"]')||{}).content",
                        state -> Log.i(TAG, "page script " + state));
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                WebResourceError error) {
            if (view != webView || !request.isForMainFrame()) {
                return;
            }
            String url = request.getUrl().toString();
            CharSequence description = error.getDescription();
            // Loads this activity stopped itself are no errors.
            if (url.equals(blockedUrl) || (description != null
                    && description.toString().contains("ERR_ABORTED"))) {
                return;
            }
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "load error code=" + error.getErrorCode() + " " + description
                        + " url=" + url);
            }
            loadFailed = true;
            failedUrl = url;
            showError(error.getErrorCode() == ERROR_FAILED_SSL_HANDSHAKE
                    ? R.string.load_error_tls : R.string.load_error_network);
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler sslHandler, SslError error) {
            sslHandler.cancel();
            // Only for the page itself; a refused image or script just does not load.
            String url = error.getUrl();
            if (view == webView && url != null
                    && (url.equals(loadingUrl) || url.equals(view.getUrl()))) {
                loadFailed = true;
                failedUrl = url;
                showError(R.string.load_error_tls);
            }
        }

        @TargetApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == webView) {
                onRendererGone();
            }
            return true;
        }
    }

    // --- page requests -------------------------------------------------------------------------

    private final class Chrome extends WebChromeClient {
        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                Message resultMsg) {
            if (view != webView || !isUserGesture) {
                return false;
            }
            closePopup();
            popup = new WebView(MainActivity.this);
            popup.setWebViewClient(new Popup());
            ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup);
            resultMsg.sendToTarget();
            return true;
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                FileChooserParams params) {
            finishFileChooser(null);
            fileCallback = callback;
            try {
                startActivityForResult(Intent.createChooser(pickIntent(params), null),
                        REQUEST_FILE);
            } catch (ActivityNotFoundException | SecurityException e) {
                finishFileChooser(null);
                Downloads.toast(MainActivity.this, getString(R.string.no_app));
            }
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (fullscreenView != null) {
                callback.onCustomViewHidden();
                return;
            }
            fullscreenView = view;
            fullscreenCallback = callback;
            view.setBackgroundColor(Color.BLACK);
            ((ViewGroup) root).addView(view, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyFullscreen();
        }

        @Override
        public void onHideCustomView() {
            leaveFullscreen();
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            request.deny();
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin,
                GeolocationPermissions.Callback callback) {
            callback.invoke(origin, false, false);
        }

        @Override
        public void onReceivedTitle(WebView view, String value) {
            if (view == webView) {
                title = value;
                if (BuildConfig.DEBUG) {
                    Log.i(TAG, "title=" + value);
                }
            }
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage message) {
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "console " + message.messageLevel() + ": " + message.message()
                        + " (" + message.sourceId() + ":" + message.lineNumber() + ")");
            }
            return true;
        }
    }

    /** Catches the address of a new window, opens it outside the app and goes away. */
    private final class Popup extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            opened(view, request.getUrl().toString());
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (!"about:blank".equals(url)) {
                view.stopLoading();
                opened(view, url);
            }
        }

        @TargetApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == popup) {
                closePopup();
            }
            return true;
        }

        private void opened(WebView view, String url) {
            if (view != popup) {
                return;
            }
            popup = null;
            ExternalLinks.open(MainActivity.this, url);
            // Not from inside its own callback.
            handler.post(view::destroy);
        }
    }

    private void closePopup() {
        if (popup != null) {
            popup.destroy();
            popup = null;
        }
    }

    /** {@code params.createIntent()} only knows the first accepted type and a single file. */
    private static Intent pickIntent(WebChromeClient.FileChooserParams params) {
        Intent pick = params.createIntent();
        List<String> types = new ArrayList<>();
        boolean extensions = false;
        for (String accept : params.getAcceptTypes()) {
            for (String type : accept.split(",")) {
                type = type.trim();
                if (type.contains("/")) {
                    types.add(type);
                } else if (!type.isEmpty()) {
                    extensions = true; // ".epub" and the like: no picker filters by these.
                }
            }
        }
        pick.setType(types.size() == 1 && !extensions ? types.get(0) : "*/*");
        if (types.size() > 1 && !extensions) {
            pick.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
        }
        if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        return pick;
    }

    /** Only content: URIs: a file: URI from another app could point into this app's own data. */
    private static void addContent(List<Uri> uris, Uri uri) {
        if (uri != null && "content".equals(uri.getScheme())) {
            uris.add(uri);
        }
    }

    /** Every file chooser callback of the web view has to be answered exactly once. */
    private void finishFileChooser(Uri[] files) {
        ValueCallback<Uri[]> callback = fileCallback;
        fileCallback = null;
        if (callback != null) {
            callback.onReceiveValue(files);
        }
    }

    // --- downloads -----------------------------------------------------------------------------

    private void download(String url, String userAgent, String disposition, String mimeType) {
        if (url.startsWith("blob:")) {
            if (!bridge || webView == null || !isOwnOrOwnBlob(url) || !isOwn(webView.getUrl())) {
                Downloads.toast(this, getString(R.string.download_failed));
                return;
            }
            // Only the page can read it: ask its script, which answers with a "blob" message.
            wantedBlobs.add(url);
            webView.evaluateJavascript("typeof window.tsundokuAppBlob==='function'"
                    + "&&(window.tsundokuAppBlob(" + JSONObject.quote(url) + "),true)", result -> {
                        if (!"true".equals(result) && wantedBlobs.remove(url)) {
                            Downloads.toast(this, getString(R.string.download_failed));
                        }
                    });
        } else if (isOwn(url)) {
            Downloads.enqueue(this, url, userAgent, disposition, mimeType);
        } else {
            ExternalLinks.open(this, url);
        }
    }

    // --- messages from the page ----------------------------------------------------------------

    private void onMessage(WebMessageCompat message) {
        if (message.getType() != WebMessageCompat.TYPE_STRING) {
            return;
        }
        String data = message.getData();
        if (data == null || data.length() > MAX_MESSAGE_CHARS) {
            return;
        }
        try {
            JSONObject json = new JSONObject(data);
            String type = json.optString("type");
            if (type.equals("bar")) {
                onBarColor(json.optString("color"));
            } else if (type.equals("blob")) {
                onBlob(json);
            } else if (type.equals("awake")) {
                onAwake(json.opt("on"));
            }
        } catch (JSONException ignored) {
            // Not a message of the app's script.
        }
    }

    private void onBarColor(String value) {
        Integer color = value.startsWith("#")
                ? ServerStore.parseHexColor(value.substring(1)) : null;
        if (color == null) {
            Log.w(TAG, "unusable bar color " + value);
            return;
        }
        pageColor = color;
        if (debugUrl == null) {
            // For the next start, per light and dark phone mode.
            ServerStore.setBarColor(this, SystemBars.isNight(this), color);
        }
        applySystemBars();
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "bar color=" + value);
        }
    }

    /** The reader wants the screen to stay on, or no longer does. */
    private void onAwake(Object on) {
        if (!(on instanceof Boolean)) {
            return;
        }
        keepScreenOn((Boolean) on);
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "awake=" + on);
        }
    }

    /** A window flag, so it also holds in the reader's fullscreen view and needs no permission. */
    private void keepScreenOn(boolean on) {
        if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void onBlob(JSONObject json) {
        String url = json.optString("url");
        if (!wantedBlobs.remove(url)) {
            return;
        }
        String base64 = json.optString("data", null);
        byte[] bytes = null;
        if (base64 != null) {
            try {
                bytes = Base64.decode(base64, Base64.DEFAULT);
            } catch (IllegalArgumentException ignored) {
                // Reported below.
            }
        }
        if (bytes == null) {
            Downloads.toast(this, getString(R.string.download_failed));
            return;
        }
        String mimeType = json.optString("mime").split(";", 2)[0].trim();
        Downloads.save(this, json.optString("name"),
                mimeType.isEmpty() ? "application/octet-stream" : mimeType, bytes);
    }

    private void requestBarColor() {
        if (bridge && webView != null && isOwn(webView.getUrl())) {
            webView.evaluateJavascript(
                    "window.tsundokuAppReport&&window.tsundokuAppReport()", null);
        }
    }

    // --- error view ----------------------------------------------------------------------------

    private void showError(int messageRes) {
        hideError();
        keepScreenOn(false);
        // Inflated on demand, so that it follows the current light or dark mode.
        errorView = LayoutInflater.from(this).inflate(R.layout.view_load_error, content, false);
        ((TextView) errorView.findViewById(R.id.load_error_message)).setText(messageRes);
        errorView.findViewById(R.id.load_error_retry).setOnClickListener(v -> {
            hideError();
            if (webView != null || openWebView()) {
                load(failedUrl != null ? failedUrl : base + "/");
            }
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

    // --- window, system bars and fullscreen ----------------------------------------------------

    private void setUpWindow() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false); // Edge to edge as from Android 15.
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // No translucent scrim over the bar colour.
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
    }

    /**
     * Keeps the page clear of bars, cutout and keyboard by padding the root, and tells the web view
     * that there are none: new web views would apply them a second time. In fullscreen the page gets
     * bars and cutout itself (env(safe-area-inset-*)), only the keyboard is still padded.
     */
    @SuppressWarnings("deprecation")
    private void applyInsets() {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            boolean fullscreen = fullscreenView != null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                int bars = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
                int types = fullscreen
                        ? WindowInsets.Type.ime() : bars | WindowInsets.Type.ime();
                Insets i = insets.getInsets(types);
                v.setPadding(i.left, i.top, i.right, i.bottom);
                WindowInsets.Builder used =
                        new WindowInsets.Builder(insets).setInsets(types, Insets.NONE);
                if (!fullscreen) {
                    used.setInsetsIgnoringVisibility(bars, Insets.NONE).setDisplayCutout(null);
                }
                return used.build();
            }
            if (fullscreen) {
                v.setPadding(0, 0, 0, 0);
                return insets;
            }
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            WindowInsets used = insets.replaceSystemWindowInsets(0, 0, 0, 0);
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? used.consumeDisplayCutout() : used;
        });
        root.requestApplyInsets();
    }

    /** The page's theme colour, else the one of the last start, else the app's background. */
    private void applySystemBars() {
        Integer color = pageColor;
        if (color == null && debugUrl == null) {
            color = ServerStore.getBarColor(this, SystemBars.isNight(this));
        }
        SystemBars.apply(this, root,
                color != null ? color : Compat.color(this, R.color.tsundoku_bg),
                fullscreenView != null);
    }

    /** Window, bars and insets for the current fullscreen state. */
    private void applyFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams params = getWindow().getAttributes();
            if (fullscreenView == null) {
                params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else {
                params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            getWindow().setAttributes(params);
        }
        applySystemBars();
        root.requestApplyInsets();
    }

    private void leaveFullscreen() {
        if (fullscreenView == null) {
            return;
        }
        ((ViewGroup) root).removeView(fullscreenView);
        WebChromeClient.CustomViewCallback callback = fullscreenCallback;
        fullscreenView = null;
        fullscreenCallback = null;
        applyFullscreen();
        callback.onCustomViewHidden();
    }
}
