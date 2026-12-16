package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen update screen of the GitHub APK (styled like the setup screen): offers a known update
 * at launch (EXTRA_FROM_LAUNCH) or, started from the "Check for updates" shortcut or the web app
 * (EXTRA_FROM_APP, which also relaunches the app when closed), checks right away. Downloads, verifies and
 * installs through PackageInstaller.
 */
public class UpdateActivity extends Activity implements InstallReceiver.Listener {
    static final String EXTRA_FROM_LAUNCH = "io.github.tsundoku_shelf.tsundoku.FROM_LAUNCH";
    static final String EXTRA_FROM_APP = "io.github.tsundoku_shelf.tsundoku.FROM_APP";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView heading;
    private TextView message;
    private View changesSection;
    private TextView changesTitle;
    private TextView changes;
    private ScrollView changesScroll;
    private ProgressBar progress;
    private Button primary;
    private Button secondary;

    private boolean fromLaunch;
    private boolean fromApp;
    private boolean busy;
    private boolean awaitingPermission;
    private UpdateClient.Release release;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Back leaves like "Later" (reopening the app), except while a download or install is
        // running. Before Android 13 back simply closes this screen.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
                        if (!busy) {
                            leave(false);
                        }
                    });
        }
        setContentView(R.layout.activity_update);
        applyInsets(findViewById(R.id.update_root), findViewById(R.id.update_scene));
        heading = findViewById(R.id.update_heading);
        message = findViewById(R.id.update_message);
        changesSection = findViewById(R.id.update_changes_section);
        changesTitle = findViewById(R.id.update_changes_title);
        changes = findViewById(R.id.update_changes);
        changesScroll = findViewById(R.id.update_changes_scroll);
        progress = findViewById(R.id.update_progress);
        primary = findViewById(R.id.update_primary);
        secondary = findViewById(R.id.update_secondary);
        fromLaunch = getIntent().getBooleanExtra(EXTRA_FROM_LAUNCH, false);
        fromApp = getIntent().getBooleanExtra(EXTRA_FROM_APP, false);
        InstallReceiver.setListener(this);

        if (savedInstanceState != null) {
            // Rotation or process restart: start over from the stored state.
            fromLaunch = savedInstanceState.getBoolean("fromLaunch", fromLaunch);
        }
        release = Updater.newerKnownRelease(this);
        if (fromLaunch && release != null) {
            showOffer();
        } else {
            startCheck();
        }
    }

    /** Before Android 13, back leaves like "Later" (see the callback in onCreate). */
    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                && !busy && event.isTracking() && !event.isCanceled()) {
            leave(false);
            return true;
        }
        return super.onKeyUp(keyCode, event);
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
                        | WindowInsets.Type.displayCutout());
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

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("fromLaunch", fromLaunch);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingPermission) {
            awaitingPermission = false;
            if (canInstall()) {
                startDownload();
            } else {
                showError(getString(R.string.update_permission_denied), true);
            }
        }
    }

    @Override
    protected void onDestroy() {
        InstallReceiver.setListener(null);
        executor.shutdownNow();
        super.onDestroy();
    }


    // --- states -------------------------------------------------------------------------------

    private void showBusy(String text, boolean indeterminate) {
        busy = true;
        heading.setText(R.string.update_title);
        changesSection.setVisibility(View.GONE);
        message.setText(text);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(indeterminate);
        primary.setVisibility(View.GONE);
        secondary.setVisibility(View.GONE);
    }

    private void showOffer() {
        busy = false;
        heading.setText(R.string.update_heading_available);
        message.setText(getString(R.string.update_available, release.versionName,
                BuildConfig.VERSION_NAME));
        progress.setVisibility(View.GONE);
        showChangelog();
        primary.setText(R.string.update_action_update);
        primary.setVisibility(View.VISIBLE);
        primary.setOnClickListener(v -> onUpdateClicked());
        secondary.setText(R.string.update_action_later);
        secondary.setVisibility(View.VISIBLE);
        secondary.setOnClickListener(v -> {
            Updater.postpone(this, release.versionCode);
            leave(true);
        });
    }

    private void showChangelog() {
        String text = release == null ? "" : renderMarkdown(release.changelog);
        if (text.isEmpty()) {
            changesSection.setVisibility(View.GONE);
            return;
        }
        changesTitle.setText(getString(R.string.update_whats_new, release.versionName));
        changes.setText(text);
        // At most 40% of the screen; the text scrolls inside.
        changesScroll.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        int maxHeight = getResources().getDisplayMetrics().heightPixels * 2 / 5;
        changes.measure(
                View.MeasureSpec.makeMeasureSpec(
                        Math.max(1, getResources().getDisplayMetrics().widthPixels
                                - 2 * getResources().getDimensionPixelSize(R.dimen.setup_padding_h)
                                - (int) (28 * getResources().getDisplayMetrics().density)),
                        View.MeasureSpec.AT_MOST),
                View.MeasureSpec.UNSPECIFIED);
        if (changes.getMeasuredHeight() > maxHeight) {
            changesScroll.getLayoutParams().height = maxHeight;
        }
        changesScroll.requestLayout();
        changesScroll.scrollTo(0, 0);
        changesSection.setVisibility(View.VISIBLE);
    }

    /** Simple Markdown to plain text: bullets, no bold/code markers, links reduced to their text. */
    static String renderMarkdown(String md) {
        if (md == null || md.trim().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String raw : md.split("\\r?\\n", -1)) {
            String line = raw.replaceAll("\\s+$", "");
            String trimmed = line.replaceAll("^\\s+", "");
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                line = "• " + trimmed.substring(2).trim();
            }
            line = line.replaceAll("!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
                    .replace("**", "")
                    .replace("`", "");
            sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    private void showUpToDate() {
        busy = false;
        heading.setText(R.string.update_heading_current);
        changesSection.setVisibility(View.GONE);
        message.setText(getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME));
        progress.setVisibility(View.GONE);
        primary.setText(R.string.update_action_close);
        primary.setVisibility(View.VISIBLE);
        primary.setOnClickListener(v -> leave(false));
        secondary.setVisibility(View.GONE);
    }

    private void showError(String text, boolean canRetry) {
        busy = false;
        heading.setText(R.string.update_title);
        changesSection.setVisibility(View.GONE);
        message.setText(text);
        progress.setVisibility(View.GONE);
        if (canRetry) {
            primary.setText(R.string.update_action_retry);
            primary.setVisibility(View.VISIBLE);
            primary.setOnClickListener(v -> {
                if (release != null) {
                    onUpdateClicked();
                } else {
                    startCheck();
                }
            });
        } else {
            secondary.setVisibility(View.GONE);
            primary.setText(R.string.update_action_close);
            primary.setVisibility(View.VISIBLE);
            primary.setOnClickListener(v -> leave(fromLaunch));
            return;
        }
        secondary.setText(R.string.update_action_close);
        secondary.setVisibility(View.VISIBLE);
        secondary.setOnClickListener(v -> leave(fromLaunch));
    }

    /**
     * Closes this screen. When it replaced the launch ({@code openApp}) or was requested by the
     * web app (whose tab is gone), it continues into the app.
     */
    private void leave(boolean openApp) {
        if ((openApp && fromLaunch) || fromApp) {
            startActivity(MainActivity.relaunchIntent(this));
        }
        finish();
    }

    // --- check --------------------------------------------------------------------------------

    private void startCheck() {
        showBusy(getString(R.string.update_checking), true);
        executor.execute(() -> {
            UpdateClient.Release r = null;
            UpdateClient.UpdateException error = null;
            try {
                r = Updater.checkNow(getApplicationContext());
            } catch (UpdateClient.UpdateException e) {
                error = e;
            }
            final UpdateClient.Release result = r;
            final UpdateClient.UpdateException err = error;
            ui.post(() -> {
                if (isDestroyed()) {
                    return;
                }
                if (err != null) {
                    release = null;
                    showError(errorText(err), true);
                } else if (result.versionCode > BuildConfig.VERSION_CODE) {
                    release = result;
                    showOffer();
                } else {
                    release = null;
                    showUpToDate();
                }
            });
        });
    }

    private String errorText(UpdateClient.UpdateException e) {
        return e.arg != 0 ? getString(e.messageRes, e.arg) : getString(e.messageRes);
    }

    // --- download and install -----------------------------------------------------------------

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || getPackageManager().canRequestPackageInstalls();
    }

    private void onUpdateClicked() {
        if (!canInstall()) {
            awaitingPermission = true;
            showBusy(getString(R.string.update_permission_needed), true);
            busy = false;
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        startDownload();
    }

    private void startDownload() {
        final UpdateClient.Release r = release;
        showBusy(getString(R.string.update_downloading, r.versionName, 0), true);
        final File dir = new File(getCacheDir(), "update");
        final File apk = new File(dir, r.apkName);
        executor.execute(() -> {
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new UpdateClient.UpdateException(R.string.update_error_offline);
                }
                final int[] last = {-1};
                UpdateClient.download(r, apk, (done, total) -> {
                    int pct = total > 0 ? (int) (done * 100 / total) : 0;
                    if (pct != last[0]) {
                        last[0] = pct;
                        ui.post(() -> {
                            if (!isDestroyed()) {
                                progress.setIndeterminate(total <= 0);
                                progress.setProgress(pct);
                                message.setText(getString(R.string.update_downloading,
                                        r.versionName, pct));
                            }
                        });
                    }
                });
                ui.post(() -> showBusy(getString(R.string.update_installing), true));
                install(apk);
            } catch (UpdateClient.UpdateException e) {
                ui.post(() -> {
                    if (!isDestroyed()) {
                        showError(errorText(e), true);
                    }
                });
            } catch (IOException | RuntimeException e) {
                //noinspection ResultOfMethodCallIgnored
                apk.delete();
                ui.post(() -> onInstallFailed(String.valueOf(e.getMessage())));
            }
        });
    }

    private void install(File apk) throws IOException {
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(getPackageName());
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("tsundoku.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }
            // The system adds the status extras, so the PendingIntent must be mutable on S+.
            // The intent is explicit (our own receiver), as Android 14 requires.
            Intent result = new Intent(this, InstallReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(this, id, result, flags);
            session.commit(pi.getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
    }

    @Override
    public void onInstallFailed(String message) {
        if (isDestroyed()) {
            return;
        }
        showError(getString(R.string.update_error_install, message), true);
    }
}
