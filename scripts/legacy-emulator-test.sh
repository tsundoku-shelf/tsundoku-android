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
server_image=ghcr.io/tsundoku-shelf/tsundoku:edge
image="system-images;android-22;default;x86_64"
tools="$ANDROID_HOME/cmdline-tools/latest/bin"
adb="$ANDROID_HOME/platform-tools/adb"
emulator_pid=""
logcat_pid=""
container=""
mkdir -p "$out"

screenshot() { timeout 30 "$adb" exec-out screencap -p > "$out/$1.png" || true; }

cleanup() {
    status=$?
    set +e
    if [ "$status" -ne 0 ]; then
        screenshot failure
        cp "$out/ui.xml" "$out/failure-ui.xml"
        echo "== Last uiautomator output"; cat "$out/uiautomator.log"
        echo "== Last view hierarchy"; tail -c 6000 "$out/ui.xml"; echo
        echo "== Log of the app"; grep -E "Tsundoku|tsundoku|Gecko|E/AndroidRuntime|FATAL" "$out/logcat.txt" | tail -n 150 | cut -c1-400
    fi
    if [ -n "$container" ]; then docker logs "$container" > "$out/server.log" 2>&1; docker rm -f "$container" >/dev/null; fi
    [ -n "$logcat_pid" ] && kill "$logcat_pid"
    timeout 30 "$adb" emu kill >/dev/null 2>&1
    [ -n "$emulator_pid" ] && kill "$emulator_pid" 2>/dev/null
    exit "$status"
}
trap cleanup EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

# Dumps the current view hierarchy (including the web page's accessibility tree) to $out/ui.xml.
dump_ui() {
    : > "$out/ui.xml"
    timeout 60 "$adb" shell uiautomator dump /data/local/tmp/ui.xml > "$out/uiautomator.log" 2>&1 || return 0
    timeout 30 "$adb" shell cat /data/local/tmp/ui.xml > "$out/ui.xml" || true
}

# wait_ui <text> <seconds>
wait_ui() {
    local end=$((SECONDS + $2))
    while [ "$SECONDS" -lt "$end" ]; do
        dump_ui
        grep -qF -- "$1" "$out/ui.xml" && return 0
        sleep 3
    done
    return 1
}

# wait_log <extended regex> <seconds>
wait_log() {
    local end=$((SECONDS + $2))
    while [ "$SECONDS" -lt "$end" ]; do
        grep -qE -- "$1" "$out/logcat.txt" && return 0
        sleep 3
    done
    return 1
}

# Taps the middle of the view with the given resource id (in the last dump).
tap_id() {
    local bounds x1 y1 x2 y2
    bounds=$(grep -oE "resource-id=\"$pkg:id/$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" "$out/ui.xml" \
        | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' | head -n 1)
    [ -n "$bounds" ] || fail "view $1 not found"
    read -r x1 y1 x2 y2 <<< "$(echo "$bounds" | tr -c '0-9' ' ')"
    "$adb" shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}

app_alive() { "$adb" shell ps | tr -d '\r' | awk -v p="$pkg" '$NF == p { found = 1 } END { exit !found }'; }

echo "== Emulator"
yes | "$tools/sdkmanager" --licenses >/dev/null || true
"$tools/sdkmanager" "platform-tools" "emulator" "$image" >/dev/null
# avdmanager and the emulator do not agree on the default folder on every runner image.
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$tools/avdmanager" create avd --force --name legacy --package "$image"
# A tablet like the target device (800x1280 dp) with a hardware keyboard.
cat >> "$ANDROID_AVD_HOME/legacy.avd/config.ini" <<'INI'
hw.lcd.width=800
hw.lcd.height=1280
hw.lcd.density=160
hw.keyboard=yes
disk.dataPartition.size=2G
INI
"$ANDROID_HOME/emulator/emulator" -avd legacy -no-window -no-audio -no-boot-anim -no-snapshot \
    -gpu swiftshader_indirect -memory 2048 > "$out/emulator.log" 2>&1 &
emulator_pid=$!
timeout 300 "$adb" wait-for-device
for _ in $(seq 1 100); do
    [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
    kill -0 "$emulator_pid" || fail "the emulator exited"
    sleep 3
done
[ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" = "1" ] || fail "the emulator did not boot"
sleep 10
"$adb" shell input keyevent 82 # unlock
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
    "$adb" shell settings put global "$scale" 0
done

echo "== Tsundoku server"
container=$(docker run -d -p 8080:8080 "$server_image")
curl --fail --silent --retry 30 --retry-delay 2 --retry-all-errors http://127.0.0.1:8080/api/v1/health
echo

echo "== Install and start"
"$adb" logcat -c
"$adb" logcat -v time > "$out/logcat.txt" &
logcat_pid=$!
"$adb" install -r "$apk" | tee "$out/install.log"
grep -q Success "$out/install.log" || fail "installation failed"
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
wait_log "TsundokuLegacy.*page stop success=true url=http://10\.0\.2\.2:8080" 180 || fail "the page did not load"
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
