#!/usr/bin/env bash
# Local debug comparison on an empty, authorized, disposable AOSP emulator only.
# Leave HOME defaults unchanged. Start with the debug APK and synthetic catalog installed.
set -euo pipefail
case "${ANDROID_SERIAL:-}" in
  emulator-5554) expected='^Android/sdk_phone64_x86_64/emu64x:15/' ;;
  emulator-5556) expected='^Android/sdk_phone_x86/generic_x86:8.0.0/' ;;
  *) echo "Expected disposable AOSP emulator" >&2; exit 2 ;;
esac
adb shell getprop ro.build.fingerprint | grep -q "$expected"
adb shell getprop sys.boot_completed | grep -q '^1'
pkg=app.lawnchair.play.layout.debug
for name in "$pkg" local.fixture.catalog; do
    adb shell pm path "$name" |grep -q '^package:'
done
out=$(mktemp -d "${1:-.}/home.XXXXXXXX")
echo "$out"
adb shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME >"$out/choices.txt"
grep -q "$pkg/app.lawnchair.LawnchairLauncher" "$out/choices.txt"
adb shell wm size >"$out/size.txt"
size=$(tail -1 "$out/size.txt" |awk '{print $NF}')
[[ $size =~ ^([0-9]+)x([0-9]+)$ ]]
w=${BASH_REMATCH[1]}
h=${BASH_REMATCH[2]}
function require_launcher() {
    local focus
    # Android 15 reports focus per display. Android 8 exposes it under windows.
    focus=$(adb shell dumpsys window displays | grep -F mCurrentFocus || true)
    if [[ -z $focus ]]; then
        focus=$(adb shell dumpsys window windows | grep -F mCurrentFocus)
    fi
    grep -F "$pkg/app.lawnchair.LawnchairLauncher" <<<"$focus" > "$out/$1-focus.txt"
}
function require_surface() {
    adb shell 'dumpsys activity top |grep -A5 "^    StateManager:"' > "$out/$1-state.txt"
    grep -qx "[[:space:]]*mCurrentStableState:$2" "$out/$1-state.txt"
    grep -qx "[[:space:]]*mState:$2" "$out/$1-state.txt"
    grep -qx '[[:space:]]*isInTransition:false' "$out/$1-state.txt"
}
function sample_launch() {
    adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME -p "$pkg" | tee "$out/$1.txt"
    # Retain a late observation even on timeout. A late render cannot pass the launch gate.
    if [ "$1" = cold ]; then sleep "${COLD_SECONDS:-${SETTLE_SECONDS:-5}}"; else sleep "${SETTLE_SECONDS:-5}"; fi
    adb exec-out screencap -p > "$out/$1.png"
    require_launcher "$1"
    adb shell dumpsys meminfo "$pkg" > "$out/$1-memory.txt"
}
function launch_events() {
    adb shell logcat -b events -d | awk -v component="$pkg/app.lawnchair.LawnchairLauncher," '
        /(am|wm)_activity_launch_time:/ && index($0,component) { print }'
}
function save_cold_events() {
    launch_events > "$out/after-cold-events.txt"
    # Ignore previous starts even when the events buffer rotated during launch.
    awk 'FILENAME == ARGV[1] { old[$0]=1; next } !($0 in old)' \
        "$out/baseline-events.txt" "$out/after-cold-events.txt" > "$out/cold-events.txt"
}
adb shell am force-stop "$pkg"
launch_events > "$out/baseline-events.txt"
# A timeout or missing StateManager must still leave a diagnostic sample.
trap 'save_cold_events || true' EXIT
sample_launch cold
require_surface cold Normal
trap - EXIT
save_cold_events
sample_launch hot
require_surface hot Normal
adb shell dumpsys gfxinfo "$pkg" reset >"$out/pre-drawer.txt"
# Match the tested gesture proportions on the 480 by 854 fixture.
adb shell input swipe "$((w*235/480))" "$((h*600/854))" "$((w*236/480))" "$((h*75/854))" 1450
sleep "${SETTLE_SECONDS:-5}"
require_launcher open
adb exec-out screencap -p >"$out/open.png"
require_surface open AllApps
adb shell dumpsys gfxinfo "$pkg" reset >"$out/drawer.txt"
adb shell input swipe "$((w*231/480))" "$((h*678/854))" "$((w*234/480))" "$((h*207/854))" 1450
sleep "${SETTLE_SECONDS:-5}"
require_launcher scroll
adb exec-out screencap -p >"$out/scroll.png"
require_surface scroll AllApps
adb shell dumpsys gfxinfo "$pkg" >"$out/scroll.txt"
adb shell dumpsys meminfo "$pkg" >"$out/scroll-memory.txt"
echo "Inspect open.png and scroll.png for drawer contents and actual scroll movement."
for stage in cold hot; do grep -q '^Status: ok' "$out/$stage.txt"; done
for stage in drawer scroll; do grep -Eq 'Total frames rendered: [1-9]' "$out/$stage.txt"; done
