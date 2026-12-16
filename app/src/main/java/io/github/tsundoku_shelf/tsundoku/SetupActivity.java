package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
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
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_BODY_BYTES = 4096;

    private EditText urlInput;
    private Button connectButton;
    private ProgressBar progress;
    private RadioGroup barGroup;
    private TextView errorView;
    private boolean checking;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_setup);

        View root = findViewById(R.id.setup_root);
        urlInput = findViewById(R.id.setup_url);
        connectButton = findViewById(R.id.setup_connect);
        progress = findViewById(R.id.setup_progress);
        errorView = findViewById(R.id.setup_error);
        barGroup = findViewById(R.id.setup_bar_group);
        barGroup.check(radioIdForColor(ServerStore.getBarColor(this)));

        applyInsets(root);

        if (savedInstanceState == null) {
            String current = ServerStore.getBaseUrl(this);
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

    /** targetSdk 36 draws edge-to-edge: pad the content by system bars, cutout and keyboard. */
    @SuppressWarnings("deprecation")
    private void applyInsets(View root) {
        final int left = root.getPaddingLeft();
        final int top = root.getPaddingTop();
        final int right = root.getPaddingRight();
        final int bottom = root.getPaddingBottom();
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
            v.setPadding(left + l, top + t, right + r, bottom + b);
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

    private static int radioIdForColor(int color) {
        switch (color) {
            case ServerStore.BAR_PAPER_LIGHT: return R.id.setup_bar_paper_light;
            case ServerStore.BAR_PAPER_DARK: return R.id.setup_bar_paper_dark;
            case ServerStore.BAR_INK_LIGHT: return R.id.setup_bar_ink_light;
            case ServerStore.BAR_INK_DARK: return R.id.setup_bar_ink_dark;
            default: return R.id.setup_bar_auto;
        }
    }

    private int selectedBarColor() {
        int id = barGroup.getCheckedRadioButtonId();
        if (id == R.id.setup_bar_paper_light) return ServerStore.BAR_PAPER_LIGHT;
        if (id == R.id.setup_bar_paper_dark) return ServerStore.BAR_PAPER_DARK;
        if (id == R.id.setup_bar_ink_light) return ServerStore.BAR_INK_LIGHT;
        if (id == R.id.setup_bar_ink_dark) return ServerStore.BAR_INK_DARK;
        return ServerStore.BAR_AUTOMATIC;
    }

    private void finishSetup(String base) {
        ServerStore.setBaseUrl(this, base);
        ServerStore.setBarColor(this, selectedBarColor());
        Intent launch = new Intent(this, MainActivity.class);
        launch.setData(Uri.parse(base + "/")); // makes a running TWA navigate to the new server
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
        finish();
    }

    private void setChecking(boolean value) {
        checking = value;
        connectButton.setEnabled(!value);
        urlInput.setEnabled(!value);
        for (int i = 0; i < barGroup.getChildCount(); i++) {
            barGroup.getChildAt(i).setEnabled(!value);
        }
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
