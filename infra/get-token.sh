#!/usr/bin/env bash
# Usage:
#   ./get-token.sh alice alice123     # user token (password grant, dev only)
#   ./get-token.sh service            # service-account token (client credentials)
set -euo pipefail

KC="${KC_URL:-http://localhost:8080}/realms/finflow/protocol/openid-connect/token"

if [[ "${1:-}" == "service" ]]; then
  curl -s "$KC" \
    -d grant_type=client_credentials \
    -d client_id=finflow-service \
    -d client_secret=dev-secret-change-me
else
  curl -s "$KC" \
    -d grant_type=password \
    -d client_id=finflow-dev-client \
    -d username="${1:?username}" \
    -d password="${2:?password}"
fi
echo
