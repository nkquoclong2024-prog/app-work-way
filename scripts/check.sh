#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "==> [1/4] KMP shared lint, JVM + contract tests, and Android compile (Gradle Wrapper)"
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
  if [[ "${CI:-}" == "true" ]]; then
    echo "ERROR: CI=true requires ANDROID_HOME or ANDROID_SDK_ROOT to run Android checks (fail-closed)." >&2
    exit 1
  fi
  for candidate in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "/usr/local/lib/android/sdk"; do
    if [[ -d "$candidate" ]]; then
      export ANDROID_HOME="$candidate"
      break
    fi
  done
fi

GRADLE_TASKS=(":shared:ktlintCheck" ":androidApp:ktlintCheck" ":shared:jvmTest")
if [[ -n "${ANDROID_HOME:-}" || -n "${ANDROID_SDK_ROOT:-}" ]]; then
  GRADLE_TASKS+=(":androidApp:compileDebugKotlin" ":androidApp:testDebugUnitTest")
fi

GRADLE_FLAGS=("--warning-mode=summary")
if [[ "${CI:-}" == "true" ]]; then
  GRADLE_FLAGS+=("--no-daemon")
fi
(cd "$ROOT_DIR/mobile" && ./gradlew "${GRADLE_TASKS[@]}" "${GRADLE_FLAGS[@]}")

echo "==> [2/4] TypeScript server workspace + contracts/OpenAPI validation (lint, typecheck, tests)"
SERVER_LOCK_STAMP="$ROOT_DIR/server/node_modules/.pnpm-lock.sha256"
SERVER_LOCK_HASH="$(python3 -c 'import hashlib, pathlib, sys; print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())' "$ROOT_DIR/server/pnpm-lock.yaml")"
if [[ ! -d "$ROOT_DIR/server/node_modules" || ! -f "$SERVER_LOCK_STAMP" || "$(cat "$SERVER_LOCK_STAMP")" != "$SERVER_LOCK_HASH" ]]; then
  pnpm --dir "$ROOT_DIR/server" install --frozen-lockfile --ignore-scripts
  printf '%s' "$SERVER_LOCK_HASH" > "$SERVER_LOCK_STAMP"
fi
pnpm --dir "$ROOT_DIR/server" run check

echo "==> [3/4] Python inference worker + scripts (ruff format, ruff check, mypy, pytest)"
VENV_DIR="$ROOT_DIR/inference/.venv"
STAMP_FILE="$VENV_DIR/.pyproject.sha256"
PYPROJECT_HASH="$(python3 -c 'import hashlib, pathlib, sys; print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())' "$ROOT_DIR/inference/pyproject.toml")"

if [[ ! -x "$VENV_DIR/bin/pytest" || ! -x "$VENV_DIR/bin/ruff" || ! -x "$VENV_DIR/bin/mypy" || ! -f "$STAMP_FILE" || "$(cat "$STAMP_FILE")" != "$PYPROJECT_HASH" ]]; then
  if [[ ! -d "$VENV_DIR" ]]; then
    python3 -m venv "$VENV_DIR"
  fi
  "$VENV_DIR/bin/pip" install --quiet -e "$ROOT_DIR/inference[dev]"
  printf '%s' "$PYPROJECT_HASH" > "$STAMP_FILE"
fi

(
  cd "$ROOT_DIR/inference"
  "$VENV_DIR/bin/ruff" format --check . "$ROOT_DIR/scripts"
  "$VENV_DIR/bin/ruff" check . "$ROOT_DIR/scripts"
  "$VENV_DIR/bin/mypy" src tests "$ROOT_DIR/scripts"
  "$VENV_DIR/bin/pytest" -v
)

echo "==> [4/4] Cross-stack enum parity, GLOSSARY bans, Seam 1 guardrails, release readiness, and iOS Swift checks"
"$VENV_DIR/bin/python" "$ROOT_DIR/scripts/check-domain-guardrails.py"
"$VENV_DIR/bin/python" "$ROOT_DIR/scripts/verify-release-readiness.py"

"$ROOT_DIR/scripts/verify-ios-swift.sh"

echo "==> All Wordway monorepo checks passed."
