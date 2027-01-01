#!/usr/bin/env bash
# Install Switchboard on a phone or tablet over adb without leaving a second copy behind.
#
# Why (Dec 10 2026): the Pixel showed two Switchboard apps. A plain `adb install` installs for every Android user on
# the device, so each install also put an unpaired copy in the Pixel's Private space, and the preview build
# (app.pmosinbox.preview, for screenshots) was left installed beside the real app. This script installs to the main
# user only and removes the preview as soon as the screenshots are taken.
#
#   scripts/device.sh install <serial> [apk]   release APK, main user only (default app/build/outputs/apk/release)
#   scripts/device.sh preview <serial> [apk]   preview APK, main user only; run `preview-off` when the shots are done
#   scripts/device.sh preview-off <serial>     uninstall the preview from every user
#   scripts/device.sh check <serial>           list Switchboard copies per user; exit 1 unless exactly one, in user 0
#
# ADB defaults to %LOCALAPPDATA%\pm-os\tools\platform-tools\adb.exe on Windows, else `adb`.
# SWITCHBOARD_SERVER_ROOT can point to the laptop checkout when it is outside the app repo's parent directory.
set -euo pipefail

cmd="${1:-}"; serial="${2:-}"; apk="${3:-}"
[ -n "$cmd" ] && [ -n "$serial" ] || { sed -n '2,15p' "$0"; exit 2; }
if [ -z "${ADB:-}" ]; then
  if [ -n "${LOCALAPPDATA:-}" ] && [ -x "$LOCALAPPDATA/pm-os/tools/platform-tools/adb.exe" ]; then
    ADB="$LOCALAPPDATA/pm-os/tools/platform-tools/adb.exe"
  else
    ADB=adb
  fi
fi
here="$(cd "$(dirname "$0")/.." && pwd)"
a() { "$ADB" -s "$serial" "$@"; }
users() { a shell pm list users | tr -d '\r' | sed -n 's/.*UserInfo{\([0-9]*\):.*/\1/p'; }

case "$cmd" in
  install)
    apk="${apk:-$here/app/build/outputs/apk/release/app-release.apk}"
    "${PYTHON:-python3}" "$here/scripts/release_switches.py" --install
    a install -r --user 0 "$apk"
    bash "$0" check "$serial"
    ;;
  preview)
    apk="${apk:-$here/app/build/outputs/apk/debug/app-debug.apk}"
    a install -r --user 0 "$apk"
    echo "preview installed for user 0; run: $0 preview-off $serial"
    ;;
  preview-off)
    for u in $(users); do a shell pm uninstall --user "$u" app.pmosinbox.preview >/dev/null 2>&1 || true; done
    a shell pm uninstall app.pmosinbox.preview >/dev/null 2>&1 || true
    bash "$0" check "$serial" || true
    ;;
  check)
    bad=0; found=0
    for u in $(users); do
      list="$(a shell pm list packages --user "$u" 2>/dev/null | tr -d '\r' | grep -E '^package:app\.pmosinbox' || true)"
      for p in $list; do
        echo "user $u: ${p#package:}"
        if [ "$u" = 0 ] && [ "$p" = "package:app.pmosinbox" ]; then found=1; else bad=1; fi
      done
    done
    if [ "$found" = 1 ] && [ "$bad" = 0 ]; then echo "ok: one Switchboard, in the main user"; else echo "not ok: expected exactly app.pmosinbox in user 0"; exit 1; fi
    ;;
  *) sed -n '2,15p' "$0"; exit 2 ;;
esac
