package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.window.OnBackInvokedDispatcher;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Asks for the address of the user's Tsundoku server, checks it, and opens it. */
public class SetupActivity extends Activity {
    /** Set by AppActionActivity: the web app asked for this screen (its browser tab is gone). */
    static final String EXTRA_FROM_APP = "io.github.tsundoku_shelf.tsundoku.FROM_APP";

    /** Normalised server address (from the website's "Open in app") to prefill; user must confirm. */
    static final String EXTRA_SERVER = "io.github.tsundoku_shelf.tsundoku.SERVER";

    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_BODY_BYTES = 4096;

    private EditText urlInput;
    private Button connectButton;
    private ProgressBar progress;
    private TextView errorView;
    private Button cancelButton;
    private boolean checking;
    private boolean hasServer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String suggested = getIntent().getStringExtra(EXTRA_SERVER);
        if (savedInstanceState == null && suggested != null
                && suggested.equals(ServerStore.getBaseUrl(this))) {
            // Already connected to this server: nothing to change, just continue into the app.
            startActivity(MainActivity.relaunchIntent(this));
            finish();
            return;
        }
        // Back leaves like "Cancel" when a server exists (reopening the app). Before Android 13
        // this is handled in onKeyUp.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leave);
        }
        setContentView(R.layout.activity_setup);
        hasServer = ServerStore.getBaseUrl(this) != null;

        View root = findViewById(R.id.setup_root);
        urlInput = findViewById(R.id.setup_url);
        connectButton = findViewById(R.id.setup_connect);
        progress = findViewById(R.id.setup_progress);
        errorView = findViewById(R.id.setup_error);
        cancelButton = findViewById(R.id.setup_cancel);
        if (hasServer) {
            cancelButton.setVisibility(View.VISIBLE);
            cancelButton.setOnClickListener(v -> leave());
        }

        applyInsets(root, findViewById(R.id.setup_scene));

        if (savedInstanceState == null) {
            String current = suggested != null ? suggested : ServerStore.getBaseUrl(this);
            if (suggested != null) {
                findViewById(R.id.setup_prefill_hint).setVisibility(View.VISIBLE);
            }
            if (current != null) {
                urlInput.setText(current);
                urlInput.setSelection(current.length());
            }
        }

        connectButton.setOnClickListener(v -> connect());
        urlInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                connect();
                return true;
            }
            return false;
        });
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && event.isTracking() && !event.isCanceled()) {
            leave();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    /** Leaves without changing the server; with a stored server, continues into the app. */
    private void leave() {
        if (hasServer) {
            startActivity(MainActivity.relaunchIntent(this));
        }
        finish();
    }

    /** targetSdk 36 draws edge-to-edge: pad the content by system bars, cutout and keyboard. */
    @SuppressWarnings("deprecation")
    private void applyInsets(View root, View scene) {
        final int left = root.getPaddingLeft();
        final int top = root.getPaddingTop();
        final int right = root.getPaddingRight();
        final int bottom = root.getPaddingBottom();
        final int sceneTop = scene.getPaddingTop();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l;
            int t;
            int r;
            int b;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                l = i.left;
                t = i.top;
                r = i.right;
                b = i.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft();
                t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight();
                b = insets.getSystemWindowInsetBottom();
            }
            // The scene band reaches under the status bar; the rest is padded.
            v.setPadding(left + l, top, right + r, bottom + b);
            scene.setPadding(scene.getPaddingLeft(), sceneTop + t, scene.getPaddingRight(),
                    scene.getPaddingBottom());
            return insets;
        });
        root.requestApplyInsets();
    }

    private void connect() {
        if (checking) {
            return;
        }
        final String base;
        try {
            base = ServerStore.normalise(urlInput.getText().toString());
        } catch (ServerStore.InvalidUrlException e) {
            showError(e.insecure ? R.string.setup_error_http : R.string.setup_error_invalid);
            return;
        }
        urlInput.setText(base);
        setChecking(true);
        new Thread(() -> {
            final int result = check(base);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                setChecking(false);
                if (result == 0) {
                    finishSetup(base);
                } else {
                    showError(result);
                }
            });
        }, "tsundoku-health-check").start();
    }

    /** Returns 0 when {@code base} answers like a Tsundoku server, otherwise an error string id. */
    private static int check(String base) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(base + "/api/v1/health").openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            conn.setUseCaches(false);
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                return R.string.setup_error_not_tsundoku;
            }
            String body = readLimited(conn.getInputStream());
            JSONObject json = new JSONObject(body);
            return json.has("status") ? 0 : R.string.setup_error_not_tsundoku;
        } catch (JSONException e) {
            return R.string.setup_error_not_tsundoku;
        } catch (IOException e) {
            return R.string.setup_error_unreachable;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readLimited(InputStream in) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = stream.read(buf)) != -1 && out.size() < MAX_BODY_BYTES) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void finishSetup(String base) {
        if (!base.equals(ServerStore.getBaseUrl(this))) {
            // A different server may use a different theme; it reports its colours again.
            ServerStore.clearBarColors(this);
        }
        ServerStore.setBaseUrl(this, base);
        Intent launch = new Intent(this, MainActivity.class);
        launch.setData(Uri.parse(base + "/")); // makes a running TWA navigate to the new server
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
        finish();
    }

    private void setChecking(boolean value) {
        checking = value;
        connectButton.setEnabled(!value);
        cancelButton.setEnabled(!value);
        connectButton.setAlpha(value ? 0.6f : 1f);
        urlInput.setEnabled(!value);
        progress.setVisibility(value ? View.VISIBLE : View.GONE);
        if (value) {
            errorView.setVisibility(View.GONE);
        }
    }

    private void showError(int messageRes) {
        errorView.setText(messageRes);
        errorView.setVisibility(View.VISIBLE);
    }
}
