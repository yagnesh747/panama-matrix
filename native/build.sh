#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="${SCRIPT_DIR}/build"
mkdir -p "${BUILD_DIR}"

UNAME_S="$(uname -s)"
if [[ "${UNAME_S}" == "Darwin" ]]; then
    OUT="${BUILD_DIR}/libpanama_matrix.dylib"
else
    OUT="${BUILD_DIR}/libpanama_matrix.so"
fi

if command -v gcc >/dev/null 2>&1; then
    CC=gcc
elif command -v clang >/dev/null 2>&1; then
    CC=clang
else
    echo "Error: neither gcc nor clang found on PATH." >&2
    exit 1
fi

echo "Building ${OUT} with ${CC}..."
"${CC}" -O3 -march=native -fPIC -shared -std=c11 -Wall -Wextra \
    -o "${OUT}" "${SCRIPT_DIR}/panama_matrix.c" -lm
echo "Built native library: ${OUT}"
