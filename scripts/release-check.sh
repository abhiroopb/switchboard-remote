#!/usr/bin/env bash
# Checks a release APK before it is published, and refuses it when any check fails:
#   - not a Tab test build (-PsbTestBuild=true skips the app lock, its version ends in -test) or a preview build;
#   - carries the certificate every published Switchboard carries, so Obtainium updates it in place;
#   - one signer, APK Signature Scheme v2 or v3, not debuggable, not test-only, no cleartext traffic;
#   - targetSdk 35 or higher (Play Protect warns about apps built for an older Android);
#   - no permission outside the list below, so a new one is a reviewed choice, never a library's side effect, and
#     none on the never list (SMS sends, receives and writes, changes to contacts, calls), whatever the list says;
#   - a version name newer than every published one, read from the GitHub project's tags: the phone compares names, so a
#     second build with the same one never reaches it (builds 37 and 40 both said 2.0.0). Run this before the tag is made.
#   scripts/release-check.sh [apk]   default app/build/outputs/apk/release/app-release.apk
# A planned certificate change sets SB_RELEASE_CERT to the new certificate's SHA-256 (colon form) for that build.
set -euo pipefail
"${PYTHON:-python3}" "$(dirname "$0")/release_switches.py" --if-present
apk="${1:-app/build/outputs/apk/release/app-release.apk}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$sdk" ] && [ -n "${LOCALAPPDATA:-}" ]; then sdk="$LOCALAPPDATA/pm-os/tools/android/sdk"; fi
if [ -z "$sdk" ]; then sdk="$HOME/Library/Android/sdk"; fi
bt="$sdk/build-tools/$(ls "$sdk/build-tools" | sort -V | tail -1)"
# Git Bash: a C:\ path in PATH would split at the drive colon.
if command -v cygpath >/dev/null 2>&1; then bt="$(cygpath -u "$bt")"; fi
PATH="$bt:$PATH"
# aapt2 and apksigner by name from the newest build-tools (apksigner.bat on Windows).
apksigner_run() { if command -v apksigner.bat >/dev/null 2>&1; then apksigner.bat "$@"; else apksigner "$@"; fi; }

# SHA-256 of the certificate on every published Switchboard (v1.5.5, v1.8.4 and v1.9.0.1 checked).
# Public: any copy of the APK shows it.
want_cert="${SB_RELEASE_CERT:-C2:F1:29:77:2F:B3:CC:0D:5D:41:DB:70:9F:E3:04:E9:39:22:D6:77:15:4C:56:8E:21:66:C7:0D:D1:35:24:0E}"
allowed_permissions="
android.permission.INTERNET
android.permission.ACCESS_NETWORK_STATE
android.permission.POST_NOTIFICATIONS
android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING
android.permission.RECEIVE_BOOT_COMPLETED
android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
android.permission.USE_BIOMETRIC
android.permission.HIDE_OVERLAY_WINDOWS
android.permission.RECORD_AUDIO
android.permission.READ_SMS
android.permission.READ_CONTACTS
app.pmosinbox.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
"
# READ_SMS (rt-28475dbb799d): text reading for Nudges, read only, added on purpose. READ_CONTACTS (rt-5822c93ad981): whether
# a chat's sender is saved, looked up on the phone, read only, added on purpose. These never ship, even if a
# later edit adds them to the list above: Switchboard never sends, receives as the SMS app, or writes texts.
never_permissions="
android.permission.SEND_SMS
android.permission.RECEIVE_SMS
android.permission.RECEIVE_MMS
android.permission.RECEIVE_WAP_PUSH
android.permission.WRITE_SMS
android.permission.BROADCAST_SMS
android.permission.WRITE_CONTACTS
android.permission.GET_ACCOUNTS
android.permission.READ_CALL_LOG
android.permission.CALL_PHONE
"

fail=0
refuse() { echo "refused: $1" >&2; fail=1; }
# grep without -q reads all its input: -q stops at the first match, and printf's broken pipe then fails the
# pipeline under pipefail, which would make a match look like no match.
has() { printf '%s\n' "$1" | grep -E -- "$2" >/dev/null; }
# The lines of $1 that start with $2, or nothing (never a failed pipeline).
lines() { printf '%s\n' "$1" | grep -E -- "$2" || true; }

badging="$(aapt2 dump badging "$apk" | tr -d '\r')"
line="$(printf '%s\n' "$badging" | head -1)"
echo "$line"
if has "$line" "versionName='[^']+-(test|preview)'"; then refuse "test or preview build"; fi
if has "$badging" "^application-debuggable"; then refuse "debuggable"; fi
if has "$badging" "^testOnly="; then refuse "test-only"; fi
version="$(printf '%s\n' "$line" | sed -nE "s/.* versionName='([^']*)'.*/\1/p")"
if newer="$(bash "$(dirname "$0")/version-check.sh" "$version")"; then echo "$newer"; else refuse "$newer"; fi

target="$(lines "$badging" "^targetSdkVersion:" | cut -d"'" -f2)"
if ! has "$target" "^[0-9]+$" || [ "$target" -lt 35 ]; then refuse "targetSdk '$target' is below 35"; fi

# uses-permission-sdk-23 too: a library can add either through the manifest merge.
while read -r perm; do
  [ -z "$perm" ] && continue
  printf '%s\n' "$allowed_permissions" | grep -xF -- "$perm" >/dev/null || refuse "permission not on the list: $perm"
  if printf '%s\n' "$never_permissions" | grep -xF -- "$perm" >/dev/null; then refuse "permission never shipped: $perm"; fi
done < <(lines "$badging" "^uses-permission(-sdk-23)?: name=" | cut -d"'" -f2)

manifest="$(aapt2 dump xmltree --file AndroidManifest.xml "$apk")"
if has "$manifest" "usesCleartextTraffic.+=true"; then refuse "cleartext traffic allowed"; fi

# The network security config overrides the manifest flag on Android 7+, so read it too. Resource paths are
# shortened in the APK, so its file comes from the resource table, by the id the manifest names.
nsc_id="$(lines "$manifest" "networkSecurityConfig" | grep -oE "@0x[0-9a-f]{8}" | head -1 | cut -c2- || true)"
nsc=""
if [ -n "$nsc_id" ]; then
  resources="$(aapt2 dump resources "$apk" | tr -d '\r')"
  nsc="$(lines "$resources" "^ +resource $nsc_id |^ +\(\) \(file\) " | grep -A1 "^ *resource $nsc_id " \
    | awk '/\(file\)/ { print $3 }' | head -1 || true)"
fi
if has "$manifest" "networkSecurityConfig"; then
  if [ -z "$nsc" ]; then
    refuse "network security config named in the manifest but not found"
  else
    config="$(aapt2 dump xmltree --file "$nsc" "$apk")"
    # aapt2 prints a compiled boolean bare (=true) and a string quoted (="user"); either form is caught, with or
    # without an attribute id in brackets.
    if has "$config" "cleartextTrafficPermitted[^=]*=\"?true"; then refuse "network security config allows cleartext"; fi
    if has "$config" "src[^=]*=\"?user"; then refuse "network security config trusts user-added certificates"; fi
  fi
fi

# apksigner prints Java native-access warnings on stderr, so stderr is shown only when it fails.
if ! certs="$(apksigner_run verify --verbose --print-certs "$apk" 2>/dev/null | tr -d '\r')"; then
  refuse "signature does not verify"
  apksigner_run verify "$apk" 2>&1 | grep -v "^WARNING" >&2 || true
  certs=""
fi
has "$certs" "^Number of signers: 1$" || refuse "not exactly one signer"
has "$certs" "^Verified using v(2|3) scheme \(APK Signature Scheme v(2|3)\): true$" \
  || refuse "no APK Signature Scheme v2 or v3 signature"
cert="$(lines "$certs" "^Signer #1 certificate SHA-256 digest: " | cut -d' ' -f6 | tr a-f A-F | sed 's/../&:/g; s/:$//')"
if [ "$cert" != "$want_cert" ]; then
  refuse "certificate '$cert' is not the published Switchboard one (README, Signing certificate)"
fi

if [ "$fail" -ne 0 ]; then exit 1; fi
echo "ok: new version $version, release build, published certificate, v2/v3 signature, targetSdk $target, permissions on the list"
