#!/usr/bin/env bash
set -euo pipefail
ASTRBOT_CONTAINER="${ASTRBOT_CONTAINER:-dafeiyu-video-astrbot-1}"
NGINX_CONTAINER="${NGINX_CONTAINER:-dafeiyu-ledger-nginx-ip}"
ROUTE_A_COMPOSE="${ROUTE_A_COMPOSE:-/root/dafeiyu/ledger-nginx-ip/compose.yaml}"
TS_COMPOSE="${TS_COMPOSE:-/root/dafeiyu/ledger-tailscale/compose.yaml}"
PUBLIC_IP="${PUBLIC_IP:-}"
[[ $# -le 1 ]] || exit 2
case "${1:---dry-run}" in
    --dry-run) echo "[DRY-RUN] Wait for receiver 401 (60s), recreate Route A with --force-recreate --pull never, check network ID and local 443 for 401. TS_ENABLED=1 includes Tailscale."; exit 0 ;;
    --execute) ;;
    *) echo "Usage: $0 [--dry-run | --execute]" >&2; exit 2 ;;
esac
[[ "$PUBLIC_IP" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || { echo 'Set PUBLIC_IP to the certificate IPv4 address' >&2; exit 2; }
for part in ${PUBLIC_IP//./ }; do
    (( 10#$part <= 255 )) || exit 2
done
[[ -f "$ROUTE_A_COMPOSE" ]] || { echo 'Missing Route A compose file' >&2; exit 2; }
if [[ "${TS_ENABLED:-0}" == 1 ]]; then
    [[ -f "$TS_COMPOSE" ]] || { echo 'Missing Tailscale compose file' >&2; exit 2; }
fi
command -v curl >/dev/null
command -v timeout >/dev/null
# Bound the entire wait, including docker startup/exec overhead. No redirects or proxy.
timeout 60 bash -ec '
    until docker exec "$1" python3 -c "
import http.client, sys
c = http.client.HTTPConnection(\"127.0.0.1\",18641,timeout=2)
c.request(\"GET\",\"/v1/reconciliation\")
sys.exit(0 if c.getresponse().status == 401 else 1)
" 2>/dev/null; do
        sleep 1
    done
' _ "$ASTRBOT_CONTAINER" || { echo 'Receiver 127.0.0.1:18641/v1/reconciliation did not return 401 within 60s' >&2; exit 1; }

ASTRBOT_ID="$(docker inspect -f '{{.Id}}' "$ASTRBOT_CONTAINER")"
[[ "$ASTRBOT_ID" =~ ^[a-f0-9]{64}$ ]] || exit 1
export ASTRBOT_ID
docker compose -f "$ROUTE_A_COMPOSE" up -d --force-recreate --pull never
check_network() {
    local mode
    mode="$(docker inspect -f '{{.HostConfig.NetworkMode}}' "$1")"
    [[ "$mode" == "container:$ASTRBOT_ID" ]] || { echo "Stale network: $1" >&2; exit 1; }
}
check_network "$NGINX_CONTAINER"
if [[ "${TS_ENABLED:-0}" == 1 ]]; then
    docker compose -f "$TS_COMPOSE" up -d --force-recreate --pull never
    check_network "${TS_CONTAINER:-dafeiyu-ledger-tailscale}"
fi
for attempt in {1..12}; do
    code="$(curl -q --noproxy '*' -sS -o /dev/null -w '%{http_code}' --max-time 4 \
        --connect-to "$PUBLIC_IP:443:127.0.0.1:443" "https://$PUBLIC_IP/v1/reconciliation" || true)"
    if [[ "$code" == 401 ]]; then
        [[ "$(docker inspect -f '{{.Id}}' "$ASTRBOT_CONTAINER")" == "$ASTRBOT_ID" ]] || exit 1
        echo 'ROUTE_A_OK local443=401'
        exit 0
    fi
    sleep 1
done
echo 'Route A local 443 did not return HTTP 401' >&2
exit 1
