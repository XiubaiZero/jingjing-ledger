#!/usr/bin/env bash
# Pure read-only certificate expiry check for Route A shortlived IP certificate.
# Returns 0 when certificate is valid for >= 48 hours (172800s); returns non-zero otherwise.

set -euo pipefail
[[ $# -le 1 ]] || exit 2
case "${1:---dry-run}" in
    --dry-run) echo "[DRY-RUN] Read-only diagnostics. Pass --execute to run."; exit 0 ;;
    --execute) ;;
    *) exit 2 ;;
esac


CERT_FILE="${CERT_FILE:-/root/dafeiyu/ledger-nginx-ip/ssl/ip.fullchain.cer}"
MIN_SECONDS="${MIN_SECONDS:-172800}"

if [ ! -f "${CERT_FILE}" ]; then
    echo "CERT_MISSING: ${CERT_FILE}" >&2
    exit 2
fi

openssl x509 -in "${CERT_FILE}" -noout -enddate -subject

if openssl x509 -in "${CERT_FILE}" -checkend "${MIN_SECONDS}" -noout >/dev/null 2>&1; then
    echo "CERT_OK: remaining validity >= ${MIN_SECONDS}s (48h)"
    exit 0
else
    echo "CERT_EXPIRING_SOON: remaining validity < ${MIN_SECONDS}s (48h)" >&2
    exit 1
fi
