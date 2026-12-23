package io.github.tsundoku_shelf.tsundoku;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/**
 * The one GeckoRuntime of the app process. Created on first use and never in Application.onCreate,
 * which Gecko's own child processes run too. No crash reporter and no telemetry are configured.
 */
final class Gecko {
    private static GeckoRuntime runtime;

    private Gecko() {}

    /** Main thread only. */
    static GeckoRuntime runtime(Context context) {
        if (runtime == null) {
            GeckoRuntimeSettings.Builder settings = new GeckoRuntimeSettings.Builder();
            settings.remoteDebuggingEnabled(BuildConfig.DEBUG);
            settings.consoleOutput(BuildConfig.DEBUG);
            settings.aboutConfigEnabled(false);
            // Also trust certificate authorities the user installed in Android (private servers).
            settings.enterpriseRootsEnabled(true);
            runtime = GeckoRuntime.create(context.getApplicationContext(), settings.build());
        }
        return runtime;
    }

    /** For background threads: creates the runtime on the main thread and waits for it. */
    static GeckoRuntime runtimeBlocking(Context context) throws IOException {
        final Context app = context.getApplicationContext();
        FutureTask<GeckoRuntime> task = new FutureTask<>(() -> runtime(app));
        new Handler(Looper.getMainLooper()).post(task);
        try {
            return task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (ExecutionException e) {
            throw new IOException("browser engine did not start", e);
        }
    }
}
