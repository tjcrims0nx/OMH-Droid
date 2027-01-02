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
# New actual native input journey: two approved refreshes in one session, one
# received then disconnected delayed read, one fresh post-reconnect approval,
# and one malformed response. Wrong bearer, canceled dialogs, navigation,
# reconnect and stale reply must contribute zero further calls.
printf '%s\n' 'evidence call /evidence-lab-native-json omjb_status' \
  'evidence call /evidence-lab-native-json omjb_status' 'evidence call /evidence-lab-delayed-json omjb_status' \
  'evidence call /evidence-lab-native-json omjb_status' 'evidence call /evidence-lab-native-invalid-json omjb_status'
} | LC_ALL=C sort > "$expected"
grep '^evidence call ' "$1" | LC_ALL=C sort > "$actual"
diff -u "$expected" "$actual"
# Require exact order and no timeout/duplicate delayed synthetic request.
printf '%s\n' 'lab delay started' 'lab delay released' 'lab delay finished' 'lab delay closed' > "$expected"
grep '^lab delay ' "$1" > "$actual"
diff -u "$expected" "$actual"
# Exact native connection identities are fixed fixture-local ordinals, never
# actual session IDs. Prove same-session repetition and fresh reconnect.
printf '%s\n' \
  'native lab denied /evidence-lab-native-json' \
  'native lab connected 1 /evidence-lab-native-json' \
  'native lab status 1 /evidence-lab-native-json' \
  'native lab status 1 /evidence-lab-native-json' \
  'native lab connected 2 /evidence-lab-delayed-json' \
  'native lab status 2 /evidence-lab-delayed-json' \
  'native lab connected 3 /evidence-lab-native-json' \
  'native lab status 3 /evidence-lab-native-json' \
  'native lab connected 4 /evidence-lab-native-invalid-json' \
  'native lab status 4 /evidence-lab-native-invalid-json' > "$expected"
grep '^native lab ' "$1" > "$actual"
diff -u "$expected" "$actual"
