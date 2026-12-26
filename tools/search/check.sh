#!/usr/bin/env bash
# Run on a host with the repository Kotlin version on PATH.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=build/search-checks
mkdir -p "$out"
kotlinc \
  lawnchair/src/app/lawnchair/search/algorithms/engine/provider/apps/AppMatcher.kt \
  lawnchair/src/app/lawnchair/ui/preferences/components/HiddenAppsInSearch.kt \
  tools/search/SearchChecks.kt -include-runtime -d "$out/checks.jar"
java -jar "$out/checks.jar"
