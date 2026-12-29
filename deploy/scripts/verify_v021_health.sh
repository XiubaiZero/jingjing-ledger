#!/usr/bin/env bash
# Pure read-only health verification script for Jingjing Ledger v0.2.1.
# Supports both Route A (nginx-ip-sidecar) and Tailscale Serve Sidecar.
# Performs zero writes, restarts, or mutations.

set -u
[[ $# -le 1 ]] || exit 2
case "${1:---dry-run}" in
    --dry-run) echo "[DRY-RUN] Read-only diagnostics. Pass --execute to run."; exit 0 ;;
    --execute) ;;
    *) exit 2 ;;
esac
failed=0

ASTRBOT_CONTAINER="${ASTRBOT_CONTAINER:-dafeiyu-video-astrbot-1}"
NGINX_CONTAINER="${NGINX_CONTAINER:-dafeiyu-ledger-nginx-ip}"
TS_CONTAINER="${TS_CONTAINER:-dafeiyu-ledger-tailscale}"
CERT_FILE="${CERT_FILE:-/root/dafeiyu/ledger-nginx-ip/ssl/ip.fullchain.cer}"
LEDGER_DB="${LEDGER_DB:-/root/dafeiyu/data/plugin_data/astrbot_plugin_jingjing_ledger/ledger.sqlite}"
RECEIVER_PORT="${RECEIVER_PORT:-18641}"

[[ "$RECEIVER_PORT" =~ ^[0-9]{1,5}$ ]] || exit 2
echo "=== [1/6] AstrBot container local receiver check (127.0.0.1:${RECEIVER_PORT}) ==="
docker exec "${ASTRBOT_CONTAINER}" python3 -c "
import http.client, sys
try:
    client = http.client.HTTPConnection('127.0.0.1', ${RECEIVER_PORT}, timeout=3)
    client.request('GET','/v1/reconciliation')
    status = client.getresponse().status
    print('RECEIVER_HTTP_STATUS=' + str(status))
    sys.exit(0 if status == 401 else 1)
except Exception as exc:
    print('RECEIVER_ERR=' + type(exc).__name__)
    sys.exit(1)
" || { echo "CHECK_1_FAILED"; failed=1; }

echo "=== [2/6] Host listening ports (80 / 443 / ${RECEIVER_PORT}) ==="
if command -v ss >/dev/null 2>&1; then
    ss -tlnp | grep -E ":(80|443|${RECEIVER_PORT})\b" || echo "HOST_PORTS_NONE"
else
    echo "ss not available"
fi

echo "=== [3/6] Sidecar status & memory ==="
docker ps --filter "name=${NGINX_CONTAINER}" --filter "name=${TS_CONTAINER}" --format "table {{.Names}}\t{{.Status}}"
docker stats --no-stream --format "table {{.Name}}\t{{.MemUsage}}\t{{.MemPerc}}" "${ASTRBOT_CONTAINER}" "${NGINX_CONTAINER}" "${TS_CONTAINER}" 2>/dev/null || true

echo "=== [4/6] Route A certificate expiry (if present) / Tailscale Serve status ==="
if [ -f "${CERT_FILE}" ]; then
    openssl x509 -in "${CERT_FILE}" -noout -enddate 2>/dev/null || true
    if openssl x509 -in "${CERT_FILE}" -checkend 172800 -noout >/dev/null 2>&1; then
        echo "CERT_STATUS=OK (>=48h)"
    else
        echo "CERT_STATUS=WARN (<48h)"
    fi
else
    echo "ROUTE_A_CERT_NOT_PRESENT"
fi
docker exec "${TS_CONTAINER}" tailscale serve status 2>/dev/null || echo "TAILSCALE_SIDECAR_NOT_RUNNING"

echo "=== [5/6] ledger.sqlite existence & permissions ==="
if [ -f "${LEDGER_DB}" ]; then
    ls -la "${LEDGER_DB}"
    stat -c "mode=%a size=%s mtime=%y" "${LEDGER_DB}" 2>/dev/null || true
else
    echo "LEDGER_DB_NOT_FOUND: ${LEDGER_DB}"
    failed=1
fi

echo "=== [6/6] Network namespace ID ==="
astrbot_id=$(docker inspect -f '{{.Id}}' "$ASTRBOT_CONTAINER") || exit 1
[[ "$astrbot_id" =~ ^[0-9a-f]{64}$ ]] || exit 1
check_network() {
    local mode running
    mode=$(docker inspect -f '{{.HostConfig.NetworkMode}}' "$1") || exit 1
    running=$(docker inspect -f '{{.State.Running}}' "$1") || exit 1
    if [[ "$mode" != "container:$astrbot_id" || "$running" != true ]]; then
        echo "NETWORK_MISMATCH_OR_STOPPED $1" >&2
        exit 1
    fi
    echo "NETWORK_OK $1"
}
case "${LEDGER_ROUTE:-a}" in
    a) check_network "$NGINX_CONTAINER" ;;
    tailscale) check_network "$TS_CONTAINER" ;;
    both) check_network "$NGINX_CONTAINER"; check_network "$TS_CONTAINER" ;;
    *) exit 2 ;;
esac
exit "$failed"
