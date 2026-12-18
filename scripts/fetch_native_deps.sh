#!/usr/bin/env bash
set -euo pipefail

# Anchor to repository root regardless of caller working directory.
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}"

# Pinned native dependency bootstrap shared by local developers and GitHub Actions CI.
SHERPA_VERSION="2.0.2"
SHERPA_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-${SHERPA_VERSION}.aar"
SHERPA_AAR="app/libs/sherpa-onnx-${SHERPA_VERSION}.aar"
SHERPA_TMP="${SHERPA_AAR}.tmp.$$"
SHERPA_SHA256="6420cfb86c2ef8462dadd77b2202b7430487bdfb2bc715e9ce2864871209a80e"

trap 'rm -rf "${SHERPA_TMP}"' EXIT

echo "=== Fetching pinned sherpa-onnx Android AAR (v${SHERPA_VERSION}) ==="
mkdir -p app/libs
curl -fSL --proto '=https' --proto-redir '=https' --tlsv1.2 --retry 3 --retry-delay 5 -o "${SHERPA_TMP}" "${SHERPA_URL}"
AAR_BYTES="$(stat -c%s "${SHERPA_TMP}" 2>/dev/null || stat -f%z "${SHERPA_TMP}")"
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA256="$(sha256sum "${SHERPA_TMP}" | awk '{print $1}')"
else
  ACTUAL_SHA256="$(shasum -a 256 "${SHERPA_TMP}" | awk '{print $1}')"
fi
echo "Fetched ${SHERPA_AAR} (${AAR_BYTES} bytes, sha256=${ACTUAL_SHA256})"
if [ "${ACTUAL_SHA256}" != "${SHERPA_SHA256}" ]; then
  echo "Error: sherpa-onnx AAR SHA-256 mismatch! Expected ${SHERPA_SHA256}, got ${ACTUAL_SHA256}"
  exit 1
fi
mv -f "${SHERPA_TMP}" "${SHERPA_AAR}"
echo "Verified sherpa-onnx AAR SHA-256: ${ACTUAL_SHA256}"
