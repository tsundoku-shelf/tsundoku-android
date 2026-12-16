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
 * package=io.github.tsundoku_shelf.tsundoku;end}, which the browser hands to this activity. "light"
 * is the bar colour for a light phone, "dark" for a dark phone (equal for a fixed Tsundoku mode).
 *
 * The browser only takes bar colours from the intent that starts the TWA, so the TWA is always
 * restarted on the given page (CLEAR_TASK removes the running TWA activity). The browser closes its
 * tab on this intent regardless of what this activity does, so not restarting would drop the user
 * on the home screen. Restart loops are prevented in the web app, which sends each colour pair only
 * once (remembered in localStorage). Colours are stored only when they changed. If the intent is
 * invalid, the app is still reopened on the stored launch URL when a server is configured.
 * As a safety net against an old cached web app that resends the colours on every load, unchanged
 * or invalid colours do not relaunch when the last relaunch here was less than 15 seconds ago.
 *
 * Security: this activity is exported and any app or website can fire the intent. The worst it
 * can do is change the bar colours (strictly validated hex) and reopen the app on the user's own
 * server (the url is accepted only on the stored server's origin), which is acceptable.
 */
public class ThemeSyncActivity extends Activity {
    private static final Pattern HEX = Pattern.compile("^[0-9a-fA-F]{6}$");
    private static final long LOOP_GUARD_MS = 15_000;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handle(getIntent());
        finish();
    }

    private void handle(Intent intent) {
        if (ServerStore.getBaseUrl(this) == null) {
            return;
        }
        Uri data = intent == null ? null : intent.getData();
        Uri target = null;
        boolean changed = false;
        if (data != null) {
            String urlParam = data.getQueryParameter("url");
            if (urlParam != null) {
                target = ServerStore.sameOriginOrNull(this, Uri.parse(urlParam));
            }

            String lightHex = data.getQueryParameter("light");
            String darkHex = data.getQueryParameter("dark");
            if (lightHex != null && darkHex != null
                    && HEX.matcher(lightHex).matches() && HEX.matcher(darkHex).matches()) {
                int light = 0xFF000000 | Integer.parseInt(lightHex, 16);
                int dark = 0xFF000000 | Integer.parseInt(darkHex, 16);
                int[] stored = ServerStore.getBarColors(this);
                if (stored == null || stored[0] != light || stored[1] != dark) {
                    ServerStore.setBarColors(this, light, dark);
                    changed = true;
                }
            }
        }
        long now = System.currentTimeMillis();
        long elapsed = now - ServerStore.getLastThemeSyncRelaunch(this);
        if (!changed && elapsed >= 0 && elapsed < LOOP_GUARD_MS) {
            return;
        }
        if (target == null) {
            String launchUrl = ServerStore.getLaunchUrl(this);
            if (launchUrl == null) {
                return;
            }
            target = Uri.parse(launchUrl);
        }

        ServerStore.setLastThemeSyncRelaunch(this, now);
        Intent restart = new Intent(this, MainActivity.class);
        restart.setData(target);
        restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(restart);
    }
}
