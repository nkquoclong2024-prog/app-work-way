#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OS_NAME="$(uname -s)"

if command -v swiftc >/dev/null 2>&1; then
  swiftc -parse "$ROOT_DIR"/mobile/iosApp/WordwayApp/*.swift
elif [[ "$OS_NAME" == "Darwin" ]]; then
  echo "ERROR: Darwin host requires swiftc for iOS Swift verification (fail-closed)." >&2
  exit 1
else
  echo "NOTE: swiftc not installed on $OS_NAME; iOS Swift checks run on macOS CI job."
  exit 0
fi

if [[ "$OS_NAME" != "Darwin" ]]; then
  echo "NOTE: Apple CryptoKit/Security Swift typecheck and crypto suite run on macOS CI job (skipping on $OS_NAME)."
  exit 0
fi

swiftc -typecheck "$ROOT_DIR/mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift"
swiftc -typecheck "$ROOT_DIR/mobile/iosApp/WordwayApp/IosGuidedUxState.swift"
swiftc -typecheck "$ROOT_DIR/mobile/iosApp/WordwayApp/IosOnnxSpeechRuntime.swift"

SWIFT_AUTH_BIN="$(mktemp "${TMPDIR:-/tmp}/wordway-ios-auth-crypto.XXXXXX")"
SWIFT_GUIDED_UX_BIN="$(mktemp "${TMPDIR:-/tmp}/wordway-ios-guided-ux.XXXXXX")"
SWIFT_ONNX_SPEECH_BIN="$(mktemp "${TMPDIR:-/tmp}/wordway-ios-onnx-speech.XXXXXX")"
trap 'rm -f "$SWIFT_AUTH_BIN" "$SWIFT_GUIDED_UX_BIN" "$SWIFT_ONNX_SPEECH_BIN"' EXIT INT TERM

swiftc -parse-as-library \
  "$ROOT_DIR/mobile/iosApp/WordwayApp/IosMomentsAuthCrypto.swift" \
  "$ROOT_DIR/scripts/verify-ios-auth-crypto.swift" \
  -o "$SWIFT_AUTH_BIN"
"$SWIFT_AUTH_BIN"

swiftc -parse-as-library \
  "$ROOT_DIR/mobile/iosApp/WordwayApp/IosGuidedUxState.swift" \
  "$ROOT_DIR/scripts/verify-ios-guided-ux.swift" \
  -o "$SWIFT_GUIDED_UX_BIN"
"$SWIFT_GUIDED_UX_BIN"

swiftc -parse-as-library \
  "$ROOT_DIR/mobile/iosApp/WordwayApp/IosOnnxSpeechRuntime.swift" \
  "$ROOT_DIR/scripts/verify-ios-onnx-speech.swift" \
  -o "$SWIFT_ONNX_SPEECH_BIN"
"$SWIFT_ONNX_SPEECH_BIN" "$ROOT_DIR"
