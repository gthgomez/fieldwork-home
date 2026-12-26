#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out="${1:-build/layout-checks}"
mkdir -p "$out"
root="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
compiler=$(dirname "$(realpath "$(command -v kotlinc)")")/../lib
deps=("$root"/org.jetbrains.kotlinx/kotlinx-serialization-{json,core}-jvm/1.13.0/*/*.jar "$root"/org.xerial/sqlite-jdbc/3.41.2.2/*/*.jar)
for dep in "${deps[@]}"; do test -f "$dep" || { echo "Missing $dep. Resolve Play debug dependencies first."; exit 1; }; done
cp=$(IFS=:; echo "${deps[*]}")
kotlinc -J-Xmx768m -Xplugin="$compiler/kotlinx-serialization-compiler-plugin.jar" -classpath "$cp" \
    lawnchair/src/app/lawnchair/layout/core/*.kt tools/layout/Checks.kt -include-runtime -d "$out/layout.jar"
java -Xmx384m -cp "$out/layout.jar:$cp" app.lawnchair.layout.core.ChecksKt "$out"
