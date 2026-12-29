#!/usr/bin/env bash
# Call after the operator's scheduled 05:00 AstrBot maintenance.
set -euo pipefail
scripts="${LEDGER_SCRIPTS:-/root/dafeiyu/ledger-scripts}"
[[ $# -le 1 ]] || exit 2
case "${1:---dry-run}" in
    --dry-run) echo "[DRY-RUN] After AstrBot: repair_route_a.sh --execute (up -d --force-recreate --pull never) then verify_v021_health.sh --execute"; exit 0 ;;
    --execute) ;;
    *) exit 2 ;;
esac
bash "$scripts/repair_route_a.sh" --execute
if [[ "${TS_ENABLED:-0}" == 1 ]]; then
    export LEDGER_ROUTE=both
fi
bash "$scripts/verify_v021_health.sh" --execute
