#!/usr/bin/env bash
# Route A: Bootstrap, issue, or renew Let's Encrypt shortlived public IP certificate (~160h validity)
# using acme.sh --webroot with zero-downtime Nginx reload.
#
# First-time bootstrap (resolves port-80/443 chicken-and-egg automatically):
#   PUBLIC_IP=<ipv4> bash cert_renew_ip.sh --execute --bootstrap
# Routine zero-downtime renewal (cron / manual):
#   PUBLIC_IP=<ipv4> bash cert_renew_ip.sh --execute

set -euo pipefail

PUBLIC_IP="${PUBLIC_IP:-}"
BASE_DIR="${BASE_DIR:-/root/dafeiyu/ledger-nginx-ip}"
WEBROOT="${WEBROOT:-${BASE_DIR}/acme-webroot}"
SSL_DIR="${SSL_DIR:-${BASE_DIR}/ssl}"
COMPOSE_FILE="${COMPOSE_FILE:-${BASE_DIR}/compose.yaml}"
BOOTSTRAP_TEMPLATE="${BOOTSTRAP_TEMPLATE:-${BASE_DIR}/nginx.bootstrap.conf.template}"
FULL_TEMPLATE="${FULL_TEMPLATE:-${BASE_DIR}/nginx.conf.template}"
NGINX_CONF="${NGINX_CONF:-${BASE_DIR}/nginx.conf}"
NGINX_CONTAINER="${NGINX_CONTAINER:-dafeiyu-ledger-nginx-ip}"
ACME_BIN="${ACME_BIN:-$HOME/.acme.sh/acme.sh}"
SERVER="letsencrypt"
EXECUTE=0
BOOTSTRAP=0
SKIP_PROBE=0

for arg in "$@"; do
    case "$arg" in
        --execute) EXECUTE=1 ;;
        --dry-run) EXECUTE=0 ;;
        --bootstrap)
            BOOTSTRAP=1
            ;;
        --staging)
            SERVER="letsencrypt_test"
            SKIP_PROBE=1
            ;;
        --skip-probe)
            SKIP_PROBE=1
            ;;
        -h|--help)
            echo "Usage: PUBLIC_IP=<ipv4> $0 [--dry-run | --execute] [--bootstrap] [--staging] [--skip-probe]"
            exit 0
            ;;
        *)
            echo "Unknown argument: $arg" >&2
            exit 2
            ;;
    esac
done

if [[ $EXECUTE == 0 ]]; then
    echo "[DRY-RUN] Certificate issuance/renewal skipped. Specify --execute."
    exit 0
fi
if [[ ! "$PUBLIC_IP" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]]; then
    echo "ERROR: PUBLIC_IP environment variable is required (e.g. PUBLIC_IP=1.2.3.4)" >&2
    exit 2
fi

if [ ! -x "${ACME_BIN}" ]; then
    echo "ERROR: acme.sh not found or not executable at ${ACME_BIN}" >&2
    exit 1
fi

mkdir -p "${WEBROOT}" "${SSL_DIR}"
chmod 700 "${SSL_DIR}"

if [ ! -f "${SSL_DIR}/ip.fullchain.cer" ]; then
    BOOTSTRAP=1
fi

if [ "${BOOTSTRAP}" -eq 1 ]; then
    if [ ! -f "${BOOTSTRAP_TEMPLATE}" ] || [ ! -f "${FULL_TEMPLATE}" ]; then
        echo "ERROR: Missing nginx templates in ${BASE_DIR}" >&2
        exit 1
    fi
    echo "[BOOTSTRAP] Rendering 80-only nginx.conf from ${BOOTSTRAP_TEMPLATE}..."
    sed "s/<PUBLIC_IP>/${PUBLIC_IP}/g" "${BOOTSTRAP_TEMPLATE}" > "${NGINX_CONF}"
    echo "[BOOTSTRAP] Starting ${NGINX_CONTAINER} on port 80 for ACME HTTP-01..."
    ASTRBOT_ID=$(docker inspect -f '{{.Id}}' "${ASTRBOT_CONTAINER:-dafeiyu-video-astrbot-1}")
    [[ "$ASTRBOT_ID" =~ ^[0-9a-f]{64}$ ]] || exit 1
    export ASTRBOT_ID
    docker compose -f "${COMPOSE_FILE}" up -d --force-recreate --pull never
fi

"${ACME_BIN}" --issue \
    --server "${SERVER}" \
    --cert-profile shortlived \
    --days 3 \
    -d "${PUBLIC_IP}" \
    --webroot "${WEBROOT}"

"${ACME_BIN}" --install-cert -d "${PUBLIC_IP}" \
    --key-file "${SSL_DIR}/ip.key" \
    --fullchain-file "${SSL_DIR}/ip.fullchain.cer" \
    --reloadcmd "docker exec ${NGINX_CONTAINER} nginx -s reload"

chmod 600 "${SSL_DIR}/ip.key"

if [ "${BOOTSTRAP}" -eq 1 ]; then
    echo "[BOOTSTRAP] Switching nginx.conf to full 80+443 config from ${FULL_TEMPLATE}..."
    sed "s/<PUBLIC_IP>/${PUBLIC_IP}/g" "${FULL_TEMPLATE}" > "${NGINX_CONF}"
    docker exec "${NGINX_CONTAINER}" nginx -t
    docker exec "${NGINX_CONTAINER}" nginx -s reload
    if [ "${SKIP_PROBE}" -eq 0 ] && command -v curl >/dev/null 2>&1; then
        HTTP_CODE="$(curl -q --noproxy "*" --connect-to "$PUBLIC_IP:443:127.0.0.1:443" -sS -o /dev/null -w "%{http_code}" --max-time 8 "https://${PUBLIC_IP}/v1/reconciliation" || echo "000")"
        echo "[BOOTSTRAP] Read-only HTTPS probe https://${PUBLIC_IP}/v1/reconciliation -> HTTP ${HTTP_CODE}"
        if [ "${HTTP_CODE}" != "401" ]; then
            echo "WARN: Expected HTTP 401 from receiver; verify plugin receiver.enabled=true and 443 mapping." >&2
        fi
    fi
fi

echo "CERT_RENEW_OK: ${PUBLIC_IP} -> ${SSL_DIR}/ip.fullchain.cer"
