#!/usr/bin/env bash
set -euo pipefail
# A blocked/denied call must never add a network request.
expected="$(mktemp)"
actual="$(mktemp)"
trap 'rm -f "$expected" "$actual"' EXIT
{
for mode in evidence-json evidence-sse; do
  for tool in omjb_compare_runs omjb_list_runs omjb_pending_reviews omjb_run_summary omjb_status; do
    printf 'evidence call /%s %s\n' "$mode" "$tool"
  done
done
# The evidence screen approves one status call and cancels the other prompts.
printf '%s\n' 'evidence call /evidence-json omjb_status'
} | LC_ALL=C sort > "$expected"
grep '^evidence call ' "$1" | LC_ALL=C sort > "$actual"
diff -u "$expected" "$actual"
