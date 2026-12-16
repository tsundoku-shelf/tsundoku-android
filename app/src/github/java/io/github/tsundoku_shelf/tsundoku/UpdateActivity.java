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
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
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
 * Dialog-style screen of the GitHub APK: offers a known update at launch (EXTRA_FROM_LAUNCH) or,
 * started from the "Check for updates" shortcut, checks right away. Downloads, verifies and
 * installs through PackageInstaller.
 */
public class UpdateActivity extends Activity implements InstallReceiver.Listener {
    static final String EXTRA_FROM_LAUNCH = "io.github.tsundoku_shelf.tsundoku.FROM_LAUNCH";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView message;
    private ProgressBar progress;
    private Button primary;
    private Button secondary;

    private boolean fromLaunch;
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
        setFinishOnTouchOutside(false);
        message = findViewById(R.id.update_message);
        progress = findViewById(R.id.update_progress);
        primary = findViewById(R.id.update_primary);
        secondary = findViewById(R.id.update_secondary);
        fromLaunch = getIntent().getBooleanExtra(EXTRA_FROM_LAUNCH, false);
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
        message.setText(text);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(indeterminate);
        primary.setVisibility(View.GONE);
        secondary.setVisibility(View.GONE);
    }

    private void showOffer() {
        busy = false;
        message.setText(getString(R.string.update_available, release.versionName,
                BuildConfig.VERSION_NAME));
        progress.setVisibility(View.GONE);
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

    private void showUpToDate() {
        busy = false;
        message.setText(getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME));
        progress.setVisibility(View.GONE);
        primary.setVisibility(View.GONE);
        secondary.setText(R.string.update_action_close);
        secondary.setVisibility(View.VISIBLE);
        secondary.setOnClickListener(v -> leave(false));
    }

    private void showError(String text, boolean canRetry) {
        busy = false;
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
            primary.setVisibility(View.GONE);
        }
        secondary.setText(R.string.update_action_close);
        secondary.setVisibility(View.VISIBLE);
        secondary.setOnClickListener(v -> leave(fromLaunch));
    }

    /** Closes this screen; when it replaced the launch, continues into the app. */
    private void leave(boolean openApp) {
        if (openApp && fromLaunch) {
            Intent launch = new Intent(this, MainActivity.class)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .putExtra(Updater.EXTRA_SKIP_PROMPT, true);
            startActivity(launch);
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
