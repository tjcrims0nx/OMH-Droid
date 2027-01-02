#!/usr/bin/env bash
# Review-only, artifact-free proof: same build-job APKs on two sequential emulators.
set -euo pipefail
set +m
[[ "$#" == 1 ]]
case "$1" in phone|tablet) profile="$1";; *) exit 2;; esac
: "${GITHUB_WORKSPACE:?}" "${GITHUB_SHA:?}" "${RUNNER_TEMP:?}"
root="$(realpath "$GITHUB_WORKSPACE")"
[[ "$root" == "$(pwd -P)" ]]
[[ "$GITHUB_SHA" =~ ^[a-f0-9]{40}$ ]]
[[ "$(git rev-parse HEAD)" == "$GITHUB_SHA" ]]
work="$(mktemp -d "$RUNNER_TEMP/omh-lab-$profile-src.XXXXXX")"
out="$root/exact-evidence-$profile"
[[ ! -e "$out" ]]
git archive "$GITHUB_SHA" | tar -x -C "$work"
ln -s "$root/harness" "$work/harness"
cd "$work"
# Keep every locally started fixture process in a group created solely for this
# disposable profile. The inherited acceptance script still closes its own
# provider and MCP fixture. Terminating this separate group also closes its
# temporary dashboard fixture before the next profile.
setsid bash tests/exact-apk/emulator.sh "$root/exact-input" "$out" "$profile" "$RUNNER_TEMP/omh-termux-prefetched.apk" &
owned_group=$!
cleanup() {
  rc=$?
  kill -TERM -- "-$owned_group" 2>/dev/null || true
  exit "$rc"
}
trap cleanup EXIT
wait "$owned_group"
