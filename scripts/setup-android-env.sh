#!/usr/bin/env bash
set -euo pipefail

# Reproducible environment setup for building Kybercall (Rust core + Android 64-bit)
NDK_VERSION="${NDK_VERSION:-28.2.13676358}"

echo "==> Checking ANDROID_HOME (${ANDROID_HOME:-unset})"
if [[ -z "${ANDROID_HOME:-}" ]]; then
  echo "ERROR: ANDROID_HOME is not set. Point it to your Android SDK directory." >&2
  exit 1
fi

echo "==> Installing Android NDK ${NDK_VERSION} (if missing)"
if [[ ! -d "${ANDROID_HOME}/ndk/${NDK_VERSION}" ]]; then
  yes | sdkmanager "ndk;${NDK_VERSION}"
fi

echo "==> Adding 64-bit Android Rust targets (arm64-v8a + x86_64)"
rustup target add aarch64-linux-android x86_64-linux-android

echo "==> Installing cargo-ndk (if missing)"
if ! command -v cargo-ndk >/dev/null 2>&1; then
  cargo install cargo-ndk --locked
fi

echo "==> Verifying native build tools"
for tool in clang cmake make protoc java gradle; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "WARNING: '$tool' not found on PATH. Install it via your package manager." >&2
  fi
done

echo "==> Kybercall Android build environment is ready."
