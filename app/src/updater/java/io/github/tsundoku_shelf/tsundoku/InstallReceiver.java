package io.github.tsundoku_shelf.tsundoku;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Handler;
import android.os.Looper;

/** Receives the PackageInstaller session result. */
public class InstallReceiver extends BroadcastReceiver {
    interface Listener {
        void onInstallFailed(String message);
    }

    private static volatile Listener listener;

    static void setListener(Listener l) {
        listener = l;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @SuppressWarnings("deprecation")
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (RuntimeException e) {
                    notifyFailure(e.getMessage());
                }
            }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            // STATUS_FAILURE_ABORTED means the user cancelled the system dialog.
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            notifyFailure(msg != null ? msg : String.valueOf(status));
        }
        // On success the system restarts the app with the new version.
    }

    private static void notifyFailure(String message) {
        final Listener l = listener;
        if (l != null) {
            new Handler(Looper.getMainLooper()).post(() -> l.onInstallFailed(String.valueOf(message)));
        }
    }
}
