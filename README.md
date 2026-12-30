# Scytale

**Scytale** is an Android-first, serverless peer-to-peer (P2P) voice and video over IP application fully secured end-to-end with [`signalapp/libsignal`](https://github.com/signalapp/libsignal).

## Architecture Highlights

- **Zero Custom Servers / Zero Build-Time Lock-In**: Runs out-of-the-box with zero configured relays (direct IP + local LAN mDNS) and lets users dynamically configure, health-probe, import/export (`scytale-net://` QR/JSON), and hot-reload custom **Iroh relays**, **Nostr (`wss://`) / WebSocket signaling relays**, **Mainline DHT / Pkarr publishers**, **Force-Relay IP-privacy mode**, and **SOCKS5 proxies** at runtime.
- **Three-Layer Cryptographic Defense-in-Depth**:
  1. **Transport**: Iroh QUIC + TLS 1.3 mutual public-key authentication (`iroh 1.7`).
  2. **Signaling, Identity & Key Exchange**: `signalapp/libsignal` (`v0.110.0`) **PQXDH** (X25519 + ML-KEM/Kyber1024), **Double Ratchet**, **SPQR** post-quantum healing, **Signal Safety Numbers** (60-digit + scannable QR), and QUIC↔Signal channel binding.
  3. **Real-Time Media Frames**: **RFC 9605 SFrame** (`AES-256-GCM` + HKDF-SHA512 + replay protection) keyed & rotated via `libsignal` over **Media over QUIC (`moq-lite-07`)**.
- **Shared Cross-Platform Rust Core**: `rust/` (`scytale-crypto`, `scytale-storage` with SQLCipher, `scytale-signaling`, `scytale-media`, `scytale-core`, `scytale-ffi` via UniFFI 0.33 + zero-copy JNI) ready for future iOS/Desktop clients.
- **Native Android Client (64-bit, `minSdk 26`)**: Kotlin + Jetpack Compose + Material 3, **`androidx.core:core-telecom`**, hardware `MediaCodec` H.264 + `CameraX` + `AudioRecord` DSP AEC, Android Keystore (StrongBox/TEE) vault key wrapping, and **16 KB ELF page-size alignment** (`arm64-v8a` + `x86_64`).

## Quick Start

```bash
# 1. Verify / install Android NDK, 64-bit Rust Android targets, and cargo-ndk
./scripts/setup-android-env.sh

# 2. Run Rust cryptographic, storage, signaling, and media tests
cd rust && cargo test --workspace

# 3. Build Android 64-bit APK (automatically compiles Rust via cargo-ndk & generates UniFFI Kotlin)
cd ../android && ./gradlew assembleDebug

# 4. Verify 16 KB ELF page-size alignment for Google Play Android 15+ compliance
cd .. && ./scripts/verify-16kb-alignment.sh
```

## Documentation

- [docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) — Complete architecture guide with Mermaid diagrams & flowcharts covering session setup, 3-layer encryption, Iroh relays & NAT hole-punching, and every network connection option.
- [docs/PROTOCOL.md](docs/PROTOCOL.md) — Three-layer cryptographic design, channel binding, wire framing, and serverless prekey lifecycle.
- [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md) — Threat mitigations, CVE-2026-113380 teardown hardening, and explicit P2P trade-offs.

## License

Copyright (C) 2026 Scytale Contributors.  
Licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0-only)** — see [LICENSE](LICENSE).
