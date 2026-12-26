#!/usr/bin/env bash
# Restore exact upstream build stubs and synthetic upstream test inputs, never local app data.
set -euo pipefail
cd "$(dirname "$0")/../.."
base=1ca9f981d8a37955118801e244d944262ae44274
cache=${1:-.gradle/lawnchair-inputs}
if [[ -z "${1:-}" ]] && ! git -C "$cache" cat-file -e "$base^{commit}" 2>/dev/null; then
    git init --bare -q "$cache"
    git -C "$cache" fetch --depth=1 --no-tags https://github.com/LawnchairLauncher/lawnchair.git "$base"
fi
git -C "$cache" cat-file -e "$base^{commit}"
while read -r sha file; do
    if [[ ! -e "$file" ]]; then
        mkdir -p "$(dirname "$file")"
        tmp=$(mktemp "$file.XXXXXXXX")
        git -C "$cache" show "$base:$file" > "$tmp"
        printf '%s  %s\n' "$sha" "$tmp" | sha256sum --check --quiet
        mv -n "$tmp" "$file"
    fi
    printf '%s  %s\n' "$sha" "$file" | sha256sum --check --quiet
done < tools/layout/upstream.sha256
echo "Verified upstream inputs at $base"
