package io.github.tsundoku_shelf.tsundoku;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import java.util.regex.Pattern;

/**
 * Receives the system bar colours from the Tsundoku web app. When the theme or light/dark mode
 * changes inside the TWA, the page navigates to
 * {@code intent://bar?light=RRGGBB&dark=RRGGBB&url=<encoded page URL>#Intent;scheme=tsundoku;
 * package=io.github.tsundoku_shelf.tsundoku;end}, which Chrome hands to this activity. "light" is
 * the bar colour for a light phone, "dark" for a dark phone (equal for a fixed Tsundoku mode).
 *
 * Chrome only takes bar colours from the intent that starts the TWA, so when the colours changed
 * the TWA is restarted on the given page (CLEAR_TASK removes the running TWA activity). Unchanged
 * colours just finish, which prevents restart loops.
 *
 * Security: this activity is exported and any app or website can fire the intent. The worst it
 * can do is change the bar colours (strictly validated hex) and reopen the app on the user's own
 * server (the url is accepted only on the stored server's origin), which is acceptable.
 */
public class ThemeSyncActivity extends Activity {
    private static final Pattern HEX = Pattern.compile("^[0-9a-fA-F]{6}$");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handle(getIntent());
        finish();
    }

    private void handle(Intent intent) {
        Uri data = intent == null ? null : intent.getData();
        if (data == null || ServerStore.getBaseUrl(this) == null) {
            return;
        }
        String lightHex = data.getQueryParameter("light");
        String darkHex = data.getQueryParameter("dark");
        if (lightHex == null || darkHex == null
                || !HEX.matcher(lightHex).matches() || !HEX.matcher(darkHex).matches()) {
            return;
        }
        int light = 0xFF000000 | Integer.parseInt(lightHex, 16);
        int dark = 0xFF000000 | Integer.parseInt(darkHex, 16);

        Uri target = null;
        String urlParam = data.getQueryParameter("url");
        if (urlParam != null) {
            target = ServerStore.sameOriginOrNull(this, Uri.parse(urlParam));
        }
        if (target == null) {
            target = Uri.parse(ServerStore.getLaunchUrl(this));
        }

        int[] stored = ServerStore.getBarColors(this);
        if (stored != null && stored[0] == light && stored[1] == dark) {
            return;
        }
        ServerStore.setBarColors(this, light, dark);

        Intent restart = new Intent(this, MainActivity.class);
        restart.setData(target);
        restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(restart);
    }
}
