# Shared by the emulator tests (sourced, not run). The sourcing script sets "pkg" (application id),
# "out" (results directory) and "log_filter" (extended regex of the log lines shown on failure).
# shellcheck shell=bash

server_image=ghcr.io/tsundoku-shelf/tsundoku:edge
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
        echo "== Log of the app"; grep -E "$log_filter" "$out/logcat.txt" | tail -n 150 | cut -c1-400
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

# start_emulator <avd name> <system image> <memory MB>, with the lines to add to the AVD's config.ini
# on standard input.
start_emulator() {
    local name="$1" image="$2" memory="$3"
    echo "== Emulator"
    yes | "$tools/sdkmanager" --licenses >/dev/null || true
    "$tools/sdkmanager" "platform-tools" "emulator" "$image" >/dev/null
    # avdmanager and the emulator do not agree on the default folder on every runner image.
    export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
    mkdir -p "$ANDROID_AVD_HOME"
    cat > "$out/avd.ini"
    echo no | "$tools/avdmanager" create avd --force --name "$name" --package "$image"
    cat "$out/avd.ini" >> "$ANDROID_AVD_HOME/$name.avd/config.ini"
    "$ANDROID_HOME/emulator/emulator" -avd "$name" -no-window -no-audio -no-boot-anim -no-snapshot \
        -gpu swiftshader_indirect -memory "$memory" > "$out/emulator.log" 2>&1 &
    emulator_pid=$!
    timeout 300 "$adb" wait-for-device
    for _ in $(seq 1 200); do
        [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
        kill -0 "$emulator_pid" || fail "the emulator exited"
        sleep 3
    done
    [ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" = "1" ] || fail "the emulator did not boot"
    sleep 10
    "$adb" shell input keyevent 82 # unlock
    local scale
    for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
        "$adb" shell settings put global "$scale" 0
    done
}

# A Tsundoku server on the host's port 8080 (the emulator reaches it at 10.0.2.2).
start_server() {
    echo "== Tsundoku server"
    container=$(docker run -d -p 8080:8080 "$server_image")
    curl --fail --silent --retry 30 --retry-delay 2 --retry-all-errors http://127.0.0.1:8080/api/v1/health
    echo
}

# install_app <apk>, and start collecting the log.
install_app() {
    echo "== Install and start"
    "$adb" logcat -c
    "$adb" logcat -v time > "$out/logcat.txt" &
    logcat_pid=$!
    "$adb" install -r "$1" | tee "$out/install.log"
    grep -q Success "$out/install.log" || fail "installation failed"
}
