#!/usr/bin/env bash
# Disposable local development signing identity only. Keep this directory private.
set -eu
cd "$(dirname "$0")/../.."
umask 077
mkdir -p .gradle
if [ ! -e .gradle/layout-debug.keystore ]; then
    keytool -genkeypair -keyalg RSA -keysize 2048 -validity 3650 -alias androiddebugkey \
        -dname 'CN=Fieldwork Local Debug' -keystore .gradle/layout-debug.keystore -storepass android -keypass android
fi
