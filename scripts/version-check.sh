#!/usr/bin/env bash
# Is this version name newer than every published one? release-check.sh asks, before the tag is made.
#   scripts/version-check.sh <version> [project]   project: the GitHub project by default, a made-up repo in the test
# Published versions are the project's v<version> tags, read live, since this clone may lack the newest. It prints one
# line, and exits 1 when the version is published, older, or can't be compared.
set -euo pipefail
version="${1:-}"
project="${2:-https://github.com/abhiroopb/switchboard-remote.git}"
number='^[0-9]+(\.[0-9]+)+$'

no() { echo "$*"; exit 1; }

[[ "$version" =~ $number ]] || no "version name '$version' is not a plain number like 2.0.1"

published=()
while read -r _ ref; do
  name="${ref#refs/tags/v}"
  if [[ "$name" =~ $number ]]; then published+=("$name"); fi
done < <(GIT_TERMINAL_PROMPT=0 GIT_ASKPASS= GCM_INTERACTIVE=never git ls-remote --tags -- "$project" 2>&1 | tr -d '\r')     # never a sign-in window
[ "${#published[@]}" -gt 0 ] || no "the published versions of $project were not readable, so version $version can't be compared"

newest="$(printf '%s\n' "${published[@]}" | sort -V | tail -n 1)"
for name in "${published[@]}"; do
  if [ "$name" = "$version" ]; then no "version $version is already published: give this build a new version name (app/build.gradle.kts)"; fi
done
if [ "$(printf '%s\n' "$newest" "$version" | sort -V | tail -n 1)" != "$version" ]; then no "version $version is older than the published $newest"; fi
echo "version $version is newer than the published $newest"
