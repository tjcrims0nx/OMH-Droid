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
# The mounted unauthenticated and authenticated screens each approve one status call.
# Canceled approvals, rejected credentials, recreation and discovery add no calls.
printf '%s\n' 'evidence call /evidence-json omjb_status' 'evidence call /evidence-auth-json omjb_status'
# Dedicated Lab mode explicitly approves one status in each test session:
# legacy/missing, available aggregate, and malformed synthetic aggregate.
printf '%s\n' 'evidence call /evidence-auth-json omjb_status' \
  'evidence call /evidence-lab-json omjb_status' 'evidence call /evidence-lab-invalid-json omjb_status'
} | LC_ALL=C sort > "$expected"
grep '^evidence call ' "$1" | LC_ALL=C sort > "$actual"
diff -u "$expected" "$actual"
