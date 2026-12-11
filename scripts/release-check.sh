#!/usr/bin/env bash
# Refuse to publish a Tab test build. A test build (-PsbTestBuild=true) skips the app lock and its version ends in -test.
#   scripts/release-check.sh [apk]   default app/build/outputs/apk/release/app-release.apk
set -euo pipefail
apk="${1:-app/build/outputs/apk/release/app-release.apk}"
bt="$(ls -d "${ANDROID_HOME:-$LOCALAPPDATA/pm-os/tools/android/sdk}"/build-tools/* | sort -V | tail -1)"
aapt="$bt/aapt2"; [ -x "$aapt.exe" ] && aapt="$aapt.exe"
line="$("$aapt" dump badging "$apk" | head -1)"
echo "$line"
case "$line" in
  *"versionName='"*"-test'"*|*"-preview'"*) echo "refused: test or preview build" >&2; exit 1 ;;
esac
echo "ok: release build"
