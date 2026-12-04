#!/usr/bin/env bash
set -euo pipefail
mkfifo dashboard-input.fifo
exec 3<>dashboard-input.fifo
export OMH_MCP_TOKEN="$(openssl rand -hex 32)"
(umask 077; printf '%s' "$OMH_MCP_TOKEN" > dashboard-fixture-token)
nohup node harness/frontend-next/scripts/stream-fixture.mjs "$(mktemp -d)" <&3 >dashboard-url.txt 2>dashboard-fixture.log &
for _ in {1..60}; do
    if [[ -s dashboard-url.txt ]]; then
        url=$(head -1 dashboard-url.txt)
        [[ "$url" =~ ^http://127\.0\.0\.1:([0-9]+)$ ]]
        adb reverse "tcp:${BASH_REMATCH[1]}" "tcp:${BASH_REMATCH[1]}"
        exit 0
    fi
    sleep 1
done
cat dashboard-fixture.log >&2
exit 1
