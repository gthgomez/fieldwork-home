#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out="$(mktemp -d "${TMPDIR:-/tmp}/home-checks.XXXXXX")"
android="${ANDROID_HOME:?Set ANDROID_HOME}/platforms/android-37.2/android.jar"
# Reuse the SQLite driver resolved by Room's compiler when available.
cached=("${GRADLE_USER_HOME:-$HOME/.gradle}"/caches/modules-2/files-2.1/org.xerial/sqlite-jdbc/3.41.2.2/*/*.jar)
jdbc="${HOME_SQLITE_JAR:-${cached[0]}}"
if [[ ! -f "$jdbc" ]]; then
    jdbc="$out/sqlite-jdbc.jar"
    curl --fail --silent --show-error --location \
        https://repo.maven.apache.org/maven2/org/xerial/sqlite-jdbc/3.41.2.2/sqlite-jdbc-3.41.2.2.jar -o "$jdbc"
fi
echo "0cdab410947e04b6743df99cf1543267ddd107357d6f76948d145be590fd497d  $jdbc" | sha256sum -c -
# The host calls the real Launcher3 grid. Only its unused ItemInfo overload needs a compile-time stub.
cat > "$out/ItemInfo.java" <<'JAVA'
package com.android.launcher3.model.data;
public class ItemInfo { public int cellX, cellY, spanX, spanY; }
JAVA
javac -cp "$android" -d "$out/classes" "$out/ItemInfo.java" src/com/android/launcher3/util/{CellAndSpan,GridOccupancy}.java
kotlinc lawnchair/src/app/lawnchair/layout/home/{FixedGrid,HomeTransaction,Reference}.kt \
    tools/layout-home/HomeChecks.kt -classpath "$out/classes:$android" -include-runtime -d "$out/tests.jar"
java -Xmx256m -cp "$out/classes:$out/tests.jar:$jdbc:$android" app.lawnchair.layout.home.HomeChecksKt "$out"
