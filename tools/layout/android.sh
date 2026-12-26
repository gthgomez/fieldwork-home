#!/usr/bin/env bash
# Launch only against a fresh, disposable, user-authorized test AVD with no user data.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=build/journey
android="$ANDROID_HOME/platforms/android-37.2/android.jar"
mkdir -p "$out/classes"
javac --release 11 -classpath "$android" -d "$out/classes" tools/layout/android/Journey.java
d8 --min-api 26 --lib "$android" --output "$out" "$out/classes/local/fixture/review/Journey.class"
aapt2 link -I "$android" -o "$out/checks.apk" --manifest tools/layout/android/AndroidManifest.xml
(cd "$out"; zip -q checks.apk classes.dex)
tools/layout/debug-key.sh
apksigner sign --ks .gradle/layout-debug.keystore --ks-pass pass:android "$out/checks.apk"
apksigner verify "$out/checks.apk"
if [ "${1:-}" = run ]; then
    case "${ANDROID_SERIAL:-}" in
        emulator-5554) fingerprint='^Android/sdk_phone64_x86_64/emu64x:15/' ;;
        emulator-5556) fingerprint='^Android/sdk_phone_x86/generic_x86:8.0.0/' ;;
        *) echo "Expected an isolated disposable AOSP test emulator." >&2; exit 1 ;;
    esac
    adb shell getprop ro.build.fingerprint | grep -q "$fingerprint"
    adb shell getprop sys.boot_completed | grep -q '^1'
    adb shell pm path app.lawnchair.play.layout.debug | grep -q '^package:'
    adb shell pm path local.fixture.catalog | grep -q '^package:'
    adb install -t -r "$out/checks.apk"
    for stage in formats cancel apply undo; do
        adb shell am force-stop app.lawnchair.play.layout.debug
        adb shell am instrument -w -r -e stage "$stage" local.fixture.review/.Journey | tee "$out/$stage.log"
        python3 tools/layout/verify_stage.py "$stage" "$out/$stage.log"
        if [ "$stage" = formats ]; then continue; fi
        adb shell run-as app.lawnchair.play.layout.debug sqlite3 databases/preferences '"PRAGMA query_only=ON; PRAGMA integrity_check; PRAGMA user_version; SELECT count(*) FROM Folders; SELECT count(*) FROM FolderItems; SELECT count(*) FROM LayoutJournal; SELECT * FROM Folders ORDER BY id; SELECT * FROM FolderItems ORDER BY id; SELECT id,length(payload) FROM LayoutJournal;"' > "$out/$stage.txt"
        python3 tools/layout/verify_stage.py "$stage" "$out/$stage.log" "$out/$stage.txt"
        capture="$stage"
        if [ "$stage" = cancel ]; then capture=preview; fi
        if [ "$stage" = apply ]; then capture=applied; fi
        adb exec-out run-as app.lawnchair.play.layout.debug cat "files/test-$capture.png" > "$out/$stage.png"
        python3 - "$out/$stage.png" <<'PY'
from pathlib import Path
import sys
png = Path(sys.argv[1]).read_bytes()
if not png.startswith(b"\x89PNG\r\n\x1a\n") or not png.endswith(b"IEND\xaeB`\x82"):
    raise SystemExit("Missing or truncated device capture")
PY
    done
fi
