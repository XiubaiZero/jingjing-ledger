#!/usr/bin/env bash
# Layered rollback helper for Jingjing Ledger v0.2.0-4G (Route A or Tailscale sidecar).
# Default mode is --dry-run (prints actions without executing).
# Pass --execute explicitly to stop/remove sidecar via docker compose down.
# NEVER deletes ledger.sqlite, AstrBot data, or phone ledger records.

set -euo pipefail

ROUTE_A_COMPOSE="${ROUTE_A_COMPOSE:-/root/dafeiyu/ledger-nginx-ip/compose.yaml}"
TS_COMPOSE="${TS_COMPOSE:-/root/dafeiyu/ledger-tailscale/compose.yaml}"
ASTRBOT_CONTAINER="${ASTRBOT_CONTAINER:-dafeiyu-video-astrbot-1}"
EXECUTE=0

for arg in "$@"; do
    case "$arg" in
        --execute)
            EXECUTE=1
            ;;
        --dry-run)
            EXECUTE=0
            ;;
        -h|--help)
            echo "Usage: $0 [--dry-run | --execute]"
            echo "  --dry-run  Print rollback plan without executing (default)"
            echo "  --execute  Stop and remove active sidecar(s) via docker compose down"
            exit 0
            ;;
        *)
            echo "Unknown argument: $arg" >&2
            exit 2
            ;;
    esac
done

echo "=== Jingjing Ledger 4G Layered Rollback Plan ==="
echo "Route A compose  : ${ROUTE_A_COMPOSE}"
echo "Tailscale compose: ${TS_COMPOSE}"
echo "Data guarantee   : ledger.sqlite and phone local ledger are preserved."

if [ "${EXECUTE}" -eq 0 ]; then
    echo "[DRY-RUN] Would stop Route A sidecar (if present): docker compose -f \"${ROUTE_A_COMPOSE}\" down"
    echo "[DRY-RUN] Would stop Tailscale sidecar (if present): docker compose -f \"${TS_COMPOSE}\" down"
    echo "[DRY-RUN] Next manual steps if needed:"
    echo "  1. Set receiver.enabled=false, notify.on_sync_success=false, report.mode=disabled in AstrBot WebUI."
    echo "  2. Optional token revocation:"
    echo "     docker exec ${ASTRBOT_CONTAINER} python3 /AstrBot/data/plugins/astrbot_plugin_jingjing_ledger/service.py revoke /AstrBot/data/plugin_data/astrbot_plugin_jingjing_ledger"
    echo "  3. On phone: Settings -> Pause Sync (do NOT uninstall app or downgrade database)."
    exit 0
fi

if [ -f "${ROUTE_A_COMPOSE}" ]; then
    echo "[EXECUTE] Stopping Route A Nginx sidecar..."
    docker compose -f "${ROUTE_A_COMPOSE}" down
fi

if [ -f "${TS_COMPOSE}" ]; then
    echo "[EXECUTE] Stopping Tailscale sidecar..."
    docker compose -f "${TS_COMPOSE}" down
fi

echo "[EXECUTE] Sidecar rollback finished. ledger.sqlite was NOT touched."
