package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * Entry for links to the app from outside, that is from a website in a browser. The Tsundoku website
 * offers this app with {@code intent://app/connect?server=<url-encoded origin>#Intent;
 * scheme=tsundoku;package=io.github.tsundoku_shelf.tsundoku;end}: the setup screen opens with that
 * address prefilled. It only prefills; nothing is switched until the user presses Connect (the usual
 * server check still runs). A server parameter that does not pass {@link ServerStore#normalise} is
 * ignored. {@code intent://app/server} (change server) and {@code intent://app/update} (check for
 * updates) work the same way; inside the app, MainActivity handles these two itself.
 *
 * Unknown paths just open the app. No UI of its own.
 *
 * Security: this activity is exported and any app or website can fire the intent. It only opens
 * our own screens (setup, update) or the app itself; it reads nothing else from the intent (besides the
 * server address, which is only prefilled) and performs no action without the user's confirmation
 * in those screens.
 */
public class AppActionActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        Uri data = intent == null ? null : intent.getData();
        String path = data == null ? null : AppLinks.path(data);
        if ("/server".equals(path)) {
            startActivity(new Intent(this, SetupActivity.class)
                    .putExtra(SetupActivity.EXTRA_FROM_APP, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        } else if ("/connect".equals(path)) {
            // Only prefills the setup screen; the user still has to press Connect.
            String server = null;
            try {
                server = ServerStore.normalise(data.getQueryParameter("server"));
            } catch (ServerStore.InvalidUrlException e) {
                // Unusable address: open setup as for "/server".
            }
            Intent setup = new Intent(this, SetupActivity.class)
                    .putExtra(SetupActivity.EXTRA_FROM_APP, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            if (server != null) {
                setup.putExtra(SetupActivity.EXTRA_SERVER, server);
            }
            startActivity(setup);
        } else if ("/update".equals(path)) {
            Updater.openUpdateScreen(this, true);
        } else {
            startActivity(MainActivity.relaunchIntent(this));
        }
        finish();
    }
}
