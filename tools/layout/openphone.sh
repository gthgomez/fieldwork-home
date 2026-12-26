#!/usr/bin/env bash
# Pass the clean external checkout and the directory from tools/layout/check.sh.
set -euo pipefail
cd "$(dirname "$0")/../.."
pin=780cbe5c8c06676b7501a4420532a08862a144ce
test "$(git -C "$1" rev-parse HEAD)" = "$pin"
dir=build/phoneuse-check
mkdir -p "$dir"
for file in mcp/McpClient.kt mcp/HttpCalls.kt model/SseParser.kt; do
    git -C "$1" show "$pin:app/src/main/java/com/phoneuse/$file" > "$dir/${file##*/}"
done
# Minimal test wiring for localization and the registry's list bound. Neither dispatches a request.
printf 'package com.phoneuse.i18n\nfun tr(english: String, korean: String) = english\n' > "$dir/English.kt"
printf 'package com.phoneuse.mcp\nobject McpRegistry { const val MAX_TOOLS_PER_SERVER = 40 }\n' > "$dir/Bound.kt"
root="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
deps=("$2/layout.jar" "$root"/org.jetbrains.kotlinx/kotlinx-serialization-{json,core}-jvm/1.13.0/*/*.jar
      "$root"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.11.0/*/*.jar
      "$root"/com.squareup.okhttp3/okhttp/4.12.0/*/*.jar "$root"/com.squareup.okio/okio-jvm/3.6.0/*/*.jar)
for f in "${deps[@]}"; do test -f "$f" || { echo "Missing test input $f"; exit 1; }; done
cp=$(IFS=:; echo "${deps[*]}")
echo "OpenPhoneUse $pin"
sha256sum "$dir"/{McpClient,HttpCalls,SseParser}.kt
kotlinc -J-Xmx640m -cp "$cp" "$dir"/*.kt tools/layout/openphone/ClientCheck.kt -d "$dir/transport.jar"
java -Xmx384m -cp "$dir/transport.jar:$cp" app.lawnchair.layout.core.ClientCheckKt
