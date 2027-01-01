#!/usr/bin/env bash
# Tests version-check.sh against made-up projects in a temp folder, and that release-check.sh asks it.
#   scripts/test-release-check.sh [published apk]   with the APK of a published version, the real check must refuse it
#                                                   (that part reads the project's tags over the network)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "${work:?}"' EXIT
fail=0

# A repo with these tags, standing in for the GitHub project.
repo() {
  local dir="$work/$1"; shift
  git init -q "$dir"
  git -C "$dir" -c user.name=test -c user.email=test@example.invalid commit -q --allow-empty -m one
  for tag in "$@"; do git -C "$dir" tag "$tag"; done
  printf '%s' "$dir"
}
# <name> <exit code> <words it says> <version> <project>
check() {
  local said code=0
  said="$(bash "$here/version-check.sh" "$4" "$5" 2>&1)" || code=$?
  if [ "$code" = "$2" ] && [[ "$said" == *"$3"* ]]; then echo "pass: $1"; else echo "FAIL: $1 (exit $code): $said"; fail=1; fi
}

shop="$(repo shop v1.9.4 v1.10.0 v2.0.0 v2.0.0-test v3 notes)"
check "the published one again" 1 "already published" 2.0.0 "$shop"
check "an older published one" 1 "already published" 1.9.4 "$shop"
check "older than the newest, by number" 1 "older than the published 2.0.0" 1.11.0 "$shop"
check "the next one" 0 "newer than the published 2.0.0" 2.0.1 "$shop"
check "ten comes after nine" 0 "newer" 2.0.10 "$(repo ten v2.0.9)"
check "a test name" 1 "not a plain number" 2.0.1-test "$shop"
check "no name" 1 "not a plain number" "" "$shop"
check "a project that can't be read" 1 "not readable" 2.0.1 "$work/none"
check "a project with no version tags" 1 "not readable" 2.0.1 "$(repo bare notes)"

if [ -n "${1:-}" ]; then
  said="$(bash "$here/release-check.sh" "$1" 2>&1)" && code=0 || code=$?
  if [ "$code" != 0 ] && [[ "$said" == *"refused: version "*" is already published"* ]]; then echo "pass: the release check refuses a published version"
  else echo "FAIL: the release check let $1 through (exit $code): $said"; fail=1; fi
fi
exit "$fail"
