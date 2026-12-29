#!/usr/bin/env bash
# Smoke test of the github flavor on an Android 16 (API 36) x86_64 emulator. Used by CI:
#   scripts/webview-emulator-test.sh <github debug APK> [results directory]
# Needs ANDROID_HOME (with cmdline-tools), KVM, docker, curl, python3, Node 22+ and port 8080 free.
# Checks: the app starts on the setup screen; the server check works over TLS; the web app of a local
# Tsundoku server renders in the system's web view (debug builds only: plain HTTP to the emulator's
# host); the status and navigation bar have the colour the page reported, also after the phone
# switched to dark mode and back; the screen is kept on while the page asks for it. Reports (without
# failing) whether the Screen Wake Lock API works in the web view.
set -euo pipefail

apk="$1"
out="${2:-emulator-results}"
pkg=io.github.tsundoku_shelf.tsundoku
activity="$pkg/io.github.tsundoku_shelf.tsundoku.MainActivity"
log_filter="Tsundoku|tsundoku|chromium|E/AndroidRuntime|FATAL"
# shellcheck source=scripts/emulator-lib.sh
source "$(dirname "$0")/emulator-lib.sh"

app_alive() { [ -n "$("$adb" shell pidof "$pkg" | tr -d '\r')" ]; }

# The bar colour the app applied last (from the log), as #rrggbb; empty before the first.
last_bar() {
    tr -d '\r' < "$out/logcat.txt" | grep -oE "TsundokuWebView.*bar color=#[0-9a-f]{6}" | tail -n 1 \
        | grep -oE "#[0-9a-f]{6}" || true
}

# check_screen <screenshot.png> <#rrggbb> <light|dark>: the status and navigation bar strips have the
# colour, and the page's background is light or dark.
check_screen() {
    python3 -I - "$@" <<'PY'
import struct
import sys
import zlib


def read_png(path):
    """(width, height, pixel(x, y)) of a screenshot, with Pillow if it is there."""
    try:
        from PIL import Image
    except ImportError:
        pass
    else:
        image = Image.open(path).convert('RGB')
        return image.width, image.height, lambda x, y: image.getpixel((x, y))
    # screencap writes 8 bit RGB or RGBA without interlacing.
    with open(path, 'rb') as f:
        data = f.read()
    pos, idat = 8, b''
    while pos < len(data):
        length, kind = struct.unpack('>I4s', data[pos:pos + 8])
        chunk = data[pos + 8:pos + 8 + length]
        if kind == b'IHDR':
            width, height, depth, colour, _, _, interlace = struct.unpack('>IIBBBBB', chunk)
            assert depth == 8 and colour in (2, 6) and interlace == 0, 'unexpected PNG format'
        elif kind == b'IDAT':
            idat += chunk
        pos += length + 12
    size = 3 if colour == 2 else 4
    raw = zlib.decompress(idat)
    stride = width * size
    rows, previous = [], bytearray(stride)
    for y in range(height):
        start = y * (stride + 1)
        method, row = raw[start], bytearray(raw[start + 1:start + 1 + stride])
        for i in range(stride):
            a = row[i - size] if i >= size else 0
            b = previous[i]
            c = previous[i - size] if i >= size else 0
            if method == 1:
                row[i] = (row[i] + a) & 255
            elif method == 2:
                row[i] = (row[i] + b) & 255
            elif method == 3:
                row[i] = (row[i] + (a + b) // 2) & 255
            elif method == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                row[i] = (row[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append(row)
        previous = row
    return width, height, lambda x, y: tuple(rows[y][x * size:x * size + 3])


path, colour, mode = sys.argv[1:]
width, height, pixel = read_png(path)
wanted = tuple(int(colour[i:i + 2], 16) for i in (1, 3, 5))
failed = False
for name, x, y in (('status bar', width // 2, 6), ('navigation bar', 20, height - 6)):
    got = pixel(x, y)
    if any(abs(g - w) > 3 for g, w in zip(got, wanted)):
        print('%s is #%02x%02x%02x, not %s' % ((name,) + got + (colour,)))
        failed = True
r, g, b = pixel(4, height // 2)
if ((r * 299 + g * 587 + b * 114) > 128000) != (mode == 'light'):
    print('the page is not %s: #%02x%02x%02x' % (mode, r, g, b))
    failed = True
sys.exit(1 if failed else 0)
PY
}

# wait_bars <light|dark> <screenshot name> <seconds>: until the app applied a colour of that kind and
# the screen shows it.
wait_bars() {
    local end=$((SECONDS + $3)) color sum result=""
    while [ "$SECONDS" -lt "$end" ]; do
        sleep 3
        color=$(last_bar)
        [ -n "$color" ] || continue
        sum=$((16#${color:1:2} * 299 + 16#${color:3:2} * 587 + 16#${color:5:2} * 114))
        if { [ "$1" = light ] && [ "$sum" -gt 128000 ]; } || { [ "$1" = dark ] && [ "$sum" -le 128000 ]; }; then
            screenshot "$2"
            if result=$(check_screen "$out/$2.png" "$color" "$1"); then
                echo "$1: $color"
                return 0
            fi
        fi
    done
    echo "last bar colour: $(last_bar) $result" >&2
    return 1
}

# devtools_eval <JavaScript>: its value in the app's page, through the debug build's DevTools socket.
devtools_eval() {
    local pid ws="" _
    pid=$("$adb" shell pidof "$pkg" | tr -d '\r' | cut -d ' ' -f 1)
    "$adb" forward tcp:9222 "localabstract:webview_devtools_remote_$pid" >/dev/null || return 1
    for _ in 1 2 3 4 5; do
        if curl --silent --fail --max-time 10 http://127.0.0.1:9222/json > "$out/devtools.json"; then
            ws=$(python3 -I -c 'import json, sys
pages = [t for t in json.load(sys.stdin) if t.get("type") == "page" and t.get("url", "").startswith("http")]
print(pages[0]["webSocketDebuggerUrl"] if pages else "")' < "$out/devtools.json") || ws=""
        fi
        [ -n "$ws" ] && break
        sleep 2
    done
    [ -n "$ws" ] || { echo "no page on the DevTools socket" >&2; return 1; }
    node "$(dirname "$0")/devtools-eval.mjs" "$ws" "$1"
}

# post_awake <true|false>: what the reader sends to the app.
post_awake() {
    devtools_eval "window.TsundokuApp.postMessage(JSON.stringify({type: 'awake', on: $1}))" >/dev/null
}

# The flags line(s) of the app's window; the whole dump goes to $out/<name>.txt.
window_flags() {
    timeout 30 "$adb" shell dumpsys window windows | tr -d '\r' > "$out/$1.txt"
    awk -v w=" $activity}" '
        /^ *Window #[0-9]+ / { ours = index($0, w) > 0 }
        ours && /(^|[ {])fl=/ { print }
    ' "$out/$1.txt"
}

# wait_screen_flag <on|off> <name>: until the app's window has, or no longer has, KEEP_SCREEN_ON.
wait_screen_flag() {
    local end=$((SECONDS + 15)) flags=""
    while [ "$SECONDS" -lt "$end" ]; do
        flags=$(window_flags "$2")
        if [ -n "$flags" ]; then
            if grep -qw KEEP_SCREEN_ON <<< "$flags"; then
                [ "$1" = on ] && return 0
            else
                [ "$1" = off ] && return 0
            fi
        fi
        sleep 2
    done
    echo "window flags: ${flags:-window not found}" >&2
    return 1
}

page_stops() { grep -cE "TsundokuWebView.*page stop success=true" "$out/logcat.txt" || true; }

# Whether navigator.wakeLock works in the system's web view. It needs a secure context, which
# http://10.0.2.2 is not: the server is reached as localhost. Informational, never fails the test.
report_wake_lock() {
    local result
    "$adb" reverse tcp:8080 tcp:8080 >/dev/null || { echo "adb reverse failed"; return; }
    "$adb" shell am force-stop "$pkg"
    "$adb" shell am start -W -n "$activity" --es debugUrl http://localhost:8080/
    wait_log "TsundokuWebView.*page stop success=true url=http://localhost:8080" 90 \
        || { echo "the page did not load from localhost"; return; }
    result=$(devtools_eval "(async () => {
        if (!navigator.wakeLock) return 'missing (secure context: ' + isSecureContext + ')';
        try { window.testWakeLock = await navigator.wakeLock.request('screen'); return 'ok'; }
        catch (e) { return e.name; }
    })()") || { echo "could not ask the page"; return; }
    echo "wake lock API: $result"
    if wait_screen_flag on window-wake-lock 2>/dev/null; then
        echo "window flag KEEP_SCREEN_ON: set"
    else
        echo "window flag KEEP_SCREEN_ON: not set"
    fi
    grep -E "mHoldScreen|mObscuringWindow" "$out/window-wake-lock.txt" || true
    timeout 30 "$adb" shell dumpsys window | tr -d '\r' > "$out/window-wake-lock-all.txt"
    grep -E "mHoldScreen" "$out/window-wake-lock-all.txt" || true
    timeout 30 "$adb" shell dumpsys power | tr -d '\r' > "$out/power-wake-lock.txt"
    grep -A8 -E "^Wake Locks:" "$out/power-wake-lock.txt" || true
}

# A phone (360x720 dp) with a hardware keyboard. google_apis: it brings a current Android System WebView.
start_emulator webview "system-images;android-36;google_apis;x86_64" 3072 <<'INI'
hw.lcd.width=720
hw.lcd.height=1440
hw.lcd.density=320
hw.keyboard=yes
disk.dataPartition.size=4G
INI
"$adb" shell settings put global hide_error_dialogs 1
"$adb" shell cmd uimode night no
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
    grep -qF "could not be reached" "$out/ui.xml" && fail "server unreachable: TLS failed"
    fail "no answer from the server check"
fi
screenshot 02-not-tsundoku

echo "== Web app"
"$adb" shell am force-stop "$pkg"
"$adb" shell am start -W -n "$activity" --es debugUrl http://10.0.2.2:8080/
wait_log "TsundokuWebView.*page stop success=true url=http://10\.0\.2\.2:8080" 180 || fail "the page did not load"
# The first-run page of a new server mentions where to find the setup token.
rendered=true
wait_ui "docker logs" 120 || rendered=false
screenshot 03-web-app
[ "$rendered" = true ] || fail "the web app did not render its first-run page"

echo "== Bar colours"
wait_bars light 04-light 60 || fail "the bars do not show the page's light colour"
light=$(last_bar)
"$adb" shell cmd uimode night yes
wait_bars dark 05-dark 60 || fail "the bars or the page did not turn dark"
"$adb" shell cmd uimode night no
wait_bars light 06-light-again 60 || fail "the bars or the page did not turn light again"
[ "$(last_bar)" = "$light" ] || fail "another light colour than before: $(last_bar), was $light"
app_alive || fail "the app process died"

echo "== Screen stays on"
wait_screen_flag off window-before || fail "the screen is kept on before the page asked"
post_awake true || fail "could not post to the app"
wait_screen_flag on window-awake || fail "the screen is not kept on"
post_awake false || fail "could not post to the app"
wait_screen_flag off window-released || fail "the screen is still kept on after the page released it"
post_awake true || fail "could not post to the app"
wait_screen_flag on window-awake-again || fail "the screen is not kept on again"
stops=$(page_stops)
devtools_eval "setTimeout(() => location.reload(), 100); 'reloading'" || fail "could not reload the page"
for _ in $(seq 1 30); do
    [ "$(page_stops)" -gt "$stops" ] && break
    sleep 2
done
[ "$(page_stops)" -gt "$stops" ] || fail "the page did not reload"
wait_screen_flag off window-reloaded || fail "the screen is still kept on after the page reloaded"
app_alive || fail "the app process died"

echo "== Log checks"
if grep -E "TsundokuWebView.*console .*(Uncaught|SyntaxError|ReferenceError|TypeError|Failed to load module)" "$out/logcat.txt"; then
    fail "JavaScript errors in the web app"
fi
if grep -E "TsundokuWebView.*(no page script|renderer gone)" "$out/logcat.txt"; then
    fail "the page script is missing or the renderer died"
fi
if grep -A3 "FATAL EXCEPTION" "$out/logcat.txt" | grep -F "$pkg"; then
    fail "the app crashed"
fi

echo "== Screen Wake Lock API (informational)"
report_wake_lock 2>&1 | tee "$out/wake-lock.txt" || true
echo "OK"
