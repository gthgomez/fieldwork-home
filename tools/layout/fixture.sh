#!/usr/bin/env bash
# Build an isolated, synthetic 200-activity catalog. Installation is a separate, emulator-only step.
set -eu
cd "$(dirname "$0")/../.."
out=build/fixture
mkdir -p "$out"
python3 - "$out/AndroidManifest.xml" <<'PY'
from pathlib import Path
import sys
labels = ["Teams", "Google Classroom", "Moodle", "Slack", "Outlook", "GitHub", "GitLab",
          "Learning Lab", "Study Notes", "Office Desk", "School Mail", "Quizlet", "Teams Hub"]
labels += ["Sample %03d" % i for i in range(len(labels), 200)]
xml = ['<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="local.fixture.catalog">',
       '<uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>',
       '<application android:label="Synthetic catalog" android:allowBackup="false" android:hasCode="false">',
       '<activity android:name="android.app.Activity" android:exported="true"/>']
for i,label in enumerate(labels):
    xml.append(f'<activity-alias android:name=".Item{i}" android:targetActivity="android.app.Activity" android:label="{label}" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity-alias>')
Path(sys.argv[1]).write_text("\n".join(xml+["</application></manifest>"]))
PY
tools/layout/debug-key.sh
aapt2 link -o "$out/fixture.apk" -I "$ANDROID_HOME/platforms/android-37.2/android.jar" --manifest "$out/AndroidManifest.xml"
apksigner sign --ks .gradle/layout-debug.keystore --ks-pass pass:android "$out/fixture.apk"
apksigner verify "$out/fixture.apk"
