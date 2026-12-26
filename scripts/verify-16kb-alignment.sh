#!/usr/bin/env bash
set -euo pipefail

# Verifies that every Android .so library has PT_LOAD segments aligned to >= 16 KB (0x4000),
# required by Google Play for Android 15+ 64-bit devices (effective Feb 1, 2027).

JNILIBS_DIR="${1:-$(cd "$(dirname "$0")/.." && pwd)/android/app/src/main/jniLibs}"

if [[ ! -d "$JNILIBS_DIR" ]]; then
  echo "ERROR: jniLibs directory not found: $JNILIBS_DIR" >&2
  exit 1
fi

READELF=""
if [[ -n "${ANDROID_HOME:-}" ]]; then
  READELF="$(find "${ANDROID_HOME}/ndk" -name llvm-readelf 2>/dev/null | sort -V | tail -n 1 || true)"
fi
if [[ -z "$READELF" ]]; then
  READELF="$(command -v llvm-readelf || command -v readelf || true)"
fi
if [[ -z "$READELF" ]]; then
  echo "ERROR: Neither llvm-readelf nor readelf found on PATH or inside ANDROID_HOME/ndk" >&2
  exit 1
fi

echo "==> Using ELF inspector: $READELF"
FOUND=0
FAILED=0

while IFS= read -r -d '' so_file; do
  FOUND=$((FOUND + 1))
  aligns="$("$READELF" -l "$so_file" | awk '/LOAD/ { print $NF }')"
  bad=0
  for a in $aligns; do
    dec=$((a))
    if (( dec < 16384 )); then
      bad=1
    fi
  done
  if (( bad == 1 )); then
    echo "FAIL [align < 16KB]: $so_file ($aligns)" >&2
    FAILED=1
  else
    echo "PASS [>= 16KB]:      $so_file ($aligns)"
  fi
done < <(find "$JNILIBS_DIR" -name '*.so' -print0)

if (( FOUND == 0 )); then
  echo "ERROR: No .so files found under $JNILIBS_DIR" >&2
  exit 1
fi

if (( FAILED != 0 )); then
  echo "ERROR: One or more shared libraries failed 16 KB page-size alignment." >&2
  exit 1
fi

echo "==> All ${FOUND} shared libraries passed 16 KB ELF page-size alignment."
