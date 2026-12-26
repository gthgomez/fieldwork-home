#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out="${1:-build/layout-checks}"
root="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
deps=("$root"/org.jetbrains.kotlinx/kotlinx-serialization-{json,core}-jvm/1.13.0/*/*.jar)
cp=$(IFS=:; echo "${deps[*]}")
d=lawnchair/src/app/lawnchair
kotlinc -J-Xmx768m -nowarn -classpath "$out/layout.jar:$cp:$ANDROID_HOME/platforms/android-37.2/android.jar" \
    "$d"/flowerpot/{,rules/,parser/}*.kt "$d"/util/{AppCategorizationUtils,SingletonHolder}.kt \
    tools/layout/caddy/*.kt -d "$out/comparison.jar"
java -cp "$out/comparison.jar:$out/layout.jar:$cp" app.lawnchair.layout.core.CompareKt
