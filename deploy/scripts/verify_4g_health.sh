#!/usr/bin/env bash
# --dry-run remains the default for legacy callers.
set -euo pipefail
exec bash "$(dirname "${BASH_SOURCE[0]}")/verify_v021_health.sh" "$@"
