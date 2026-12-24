#!/usr/bin/env bash
# Smoke test of the legacy flavor on an Android 5.1 (API 22) x86_64 emulator. Used by CI:
#   scripts/legacy-emulator-test.sh <x86_64 legacy debug APK> [results directory]
# Needs ANDROID_HOME (with cmdline-tools), KVM, docker, curl and port 8080 free.
# Checks: the app starts on the setup screen; the server check works over TLS with a Let's Encrypt
# certificate (which only the browser engine can verify on Android 5); the web app of a local
# Tsundoku server renders (debug builds only: plain HTTP to the emulator's host).
set -euo pipefail

apk="$1"
out="${2:-emulator-results}"
pkg=io.github.tsundoku_shelf.tsundoku.legacy
activity="$pkg/io.github.tsundoku_shelf.tsundoku.MainActivity"
log_filter="Tsundoku|tsundoku|Gecko|E/AndroidRuntime|FATAL"
# shellcheck source=scripts/emulator-lib.sh
source "$(dirname "$0")/emulator-lib.sh"

app_alive() { "$adb" shell ps | tr -d '\r' | awk -v p="$pkg" '$NF == p { found = 1 } END { exit !found }'; }

# A tablet like the target device (800x1280 dp) with a hardware keyboard.
start_emulator legacy "system-images;android-22;default;x86_64" 2048 <<'INI'
hw.lcd.width=800
hw.lcd.height=1280
hw.lcd.density=160
hw.keyboard=yes
disk.dataPartition.size=2G
INI
start_server
install_app "$apk"
"$adb" shell am start -W -n "$activity"
wait_ui "$pkg:id/setup_url" 90 || fail "the setup screen did not show"
screenshot 01-setup

echo "== Server check over TLS"
tap_id setup_url
"$adb" shell input text tsundoku-shelf.github.io
"$adb" shell input keyevent 66
if ! wait_ui "does not belong to a Tsundoku server" 120; then
    grep -qF "could not be reached" "$out/ui.xml" && fail "server unreachable: TLS through the engine failed"
    fail "no answer from the server check"
fi
screenshot 02-not-tsundoku

echo "== Web app"
"$adb" shell am force-stop "$pkg"
"$adb" shell am start -W -n "$activity" --es debugUrl http://10.0.2.2:8080/
# The web app reports its bar colours with an intent:// link while the page is still loading. The app
# refuses that load, which the engine counts as an unsuccessful page stop, so either result is fine
# here; that the page works is checked below.
wait_log "TsundokuLegacy.*page stop success=(true|false) url=http://10\.0\.2\.2:8080" 180 || fail "the page did not load"
# The first-run page of a new server mentions where to find the setup token.
rendered=true
wait_ui "docker logs" 120 || rendered=false
screenshot 03-web-app
[ "$rendered" = true ] || fail "the web app did not render its first-run page"
sleep 10
app_alive || fail "the app process died"
screenshot 04-web-app-later

echo "== Log checks"
if grep -E "GeckoConsole.*JavaScript Error.*(SyntaxError|ReferenceError|TypeError|[Mm]odule)" "$out/logcat.txt"; then
    fail "JavaScript errors in the web app"
fi
if grep -E "disallowed MIME type|Loading module from .* was blocked" "$out/logcat.txt"; then
    fail "a JavaScript module did not load"
fi
if grep -A3 "FATAL EXCEPTION" "$out/logcat.txt" | grep -F "$pkg"; then
    fail "the app crashed"
fi
if grep -E "TsundokuLegacy.*content process gone" "$out/logcat.txt"; then
    fail "a content process died"
fi
echo "OK"
