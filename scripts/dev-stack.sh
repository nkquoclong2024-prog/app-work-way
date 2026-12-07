#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VENV_PY="$ROOT_DIR/inference/.venv/bin/python"

if [[ ! -x "$VENV_PY" ]]; then
  echo "Python venv missing — bootstrapping via scripts/check.sh prerequisites..."
  python3 -m venv "$ROOT_DIR/inference/.venv"
  "$ROOT_DIR/inference/.venv/bin/pip" install --quiet -e "$ROOT_DIR/inference[dev]"
fi

if [[ ! -d "$ROOT_DIR/server/node_modules" ]]; then
  pnpm --dir "$ROOT_DIR/server" install --frozen-lockfile
fi

export WORDWAY_ENV="${WORDWAY_ENV:-development}"
export NODE_ENV="${NODE_ENV:-development}"
export WORDWAY_INFERENCE_HOST="${WORDWAY_INFERENCE_HOST:-127.0.0.1}"
export WORDWAY_INFERENCE_PORT="${WORDWAY_INFERENCE_PORT:-8090}"
export WORDWAY_INFERENCE_URL="${WORDWAY_INFERENCE_URL:-http://127.0.0.1:${WORDWAY_INFERENCE_PORT}}"
export WORDWAY_INFERENCE_BACKEND="${WORDWAY_INFERENCE_BACKEND:-fixture}"
export WORDWAY_ATTESTATION_SECRET="${WORDWAY_ATTESTATION_SECRET:-dev-attestation-secret-local}"
export WORDWAY_ADMIN_SSO_TOKEN="${WORDWAY_ADMIN_SSO_TOKEN:-dev-admin-sso-token-local}"
export WORDWAY_MODERATOR_SSO_TOKEN="${WORDWAY_MODERATOR_SSO_TOKEN:-dev-mod-sso-token-local}"
export WORDWAY_PUBLIC_BASE_URL="${WORDWAY_PUBLIC_BASE_URL:-http://127.0.0.1:9000/wordway-moments}"
export WORDWAY_S3_REGION="${WORDWAY_S3_REGION:-auto}"

_display_token() {
  local token="$1"
  if [[ "$token" == dev-* ]]; then
    printf '%s' "$token"
  else
    printf '<redacted>'
  fi
}

_STOPPING=0
_kill_tree() {
  local pid="$1"
  local sig="${2:-TERM}"
  local child
  for child in $(pgrep -P "$pid" 2>/dev/null || true); do
    _kill_tree "$child" "$sig"
  done
  pkill "-${sig}" -P "$pid" 2>/dev/null || true
  kill "-${sig}" "$pid" 2>/dev/null || true
}

PIDS=()
cleanup() {
  if (( _STOPPING )); then
    return
  fi
  _STOPPING=1
  echo ""
  echo "Stopping Wordway local stack..."
  local pid
  for pid in "${PIDS[@]:-}"; do
    [[ -n "$pid" ]] && _kill_tree "$pid" TERM
  done
  wait 2>/dev/null || true
}
trap cleanup INT TERM EXIT

"$VENV_PY" -m wordway_inference &
PIDS+=($!)

PORT=8081 HOST=127.0.0.1 pnpm --dir "$ROOT_DIR/server" run start:cloud &
PIDS+=($!)

PORT=8082 HOST=127.0.0.1 pnpm --dir "$ROOT_DIR/server" run start:moments &
PIDS+=($!)

PORT=8083 HOST=127.0.0.1 pnpm --dir "$ROOT_DIR/server" run start:admin &
PIDS+=($!)

ADMIN_TOKEN_DISPLAY="$(_display_token "$WORDWAY_ADMIN_SSO_TOKEN")"
MOD_TOKEN_DISPLAY="$(_display_token "$WORDWAY_MODERATOR_SSO_TOKEN")"

cat <<EOF

Wordway local stack is starting:
  - Inference Worker : http://127.0.0.1:${WORDWAY_INFERENCE_PORT}/healthz
  - Cloud API        : http://127.0.0.1:8081/api/cloud/v1   (health: /healthz)
  - Moments API      : http://127.0.0.1:8082/api/moments/v1 (health: /healthz)
  - Admin Ops Web    : http://127.0.0.1:8083/admin          (Bearer: ${ADMIN_TOKEN_DISPLAY})
  - Moderation Web   : http://127.0.0.1:8083/moderation     (Bearer: ${MOD_TOKEN_DISPLAY})

Press Ctrl+C to stop all services.
EOF

wait
