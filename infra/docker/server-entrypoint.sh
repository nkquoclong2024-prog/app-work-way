#!/bin/sh
set -eu

module="${WORDWAY_MODULE:-cloud}"
case "$module" in
  cloud|moments|admin-web) ;;
  *)
    echo "Unsupported WORDWAY_MODULE: $module (expected cloud | moments | admin-web)" >&2
    exit 1
    ;;
esac

exec /app/server/node_modules/.bin/tsx "/app/server/packages/${module}/src/main.ts"
