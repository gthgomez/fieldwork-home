#!/usr/bin/env bash
# Host only. Supply org.xerial:sqlite-jdbc:3.49.1.0 and a fresh output directory.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${1:?supply a fresh output directory}
jdbc=${SQLITE_JDBC:?supply the path to sqlite-jdbc-3.49.1.0.jar}
echo "5c8609d2ca341deb8c6f71778974b5ba4995c7d32d7c7c89d9392a3e72c39291  $jdbc" | sha256sum --check
mkdir "$out"
javac -d "$out" src/com/android/launcher3/widget/WidgetDropResult.java
kotlinc -classpath "$out:$jdbc" lawnchair/src/app/lawnchair/backup/{NovaArchive,NovaImportPlan}.kt \
    src/com/android/launcher3/pm/ProfileHistory.kt tools/nova/NovaChecks.kt -include-runtime -d "$out/tests.jar"
java -cp "$out:$out/tests.jar:$jdbc" app.lawnchair.backup.NovaChecksKt "$out"
