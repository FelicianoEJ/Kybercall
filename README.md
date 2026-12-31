# Kybercall

**Kybercall** is an Android-first, serverless peer-to-peer (P2P) voice, video, messaging, group chat, and encrypted file transfer application fully secured end-to-end with [`signalapp/libsignal`](https://github.com/signalapp/libsignal).

## Architecture Highlights

- **Zero Custom Servers / Zero Build-Time Lock-In**: Runs out-of-the-box with zero configured relays (direct IP + local LAN mDNS) and lets users dynamically configure, health-probe, import/export (`kybercall-net://` QR/JSON with default secret redaction), and hot-reload custom **Iroh relays** (with optional **Iroh Services RCAN API keys**, static **Bearer tokens**, and custom **QAD UDP ports**), **Nostr (`wss://`) / WebSocket signaling relays**, **Mainline DHT / Pkarr publishers**, **Force-Relay IP-privacy mode**, and **SOCKS5 proxies** at runtime.
- **Three-Layer Cryptographic Defense-in-Depth**:
  1. **Transport**: Iroh QUIC + post-quantum ML-KEM TLS 1.3 mutual Ed25519 `EndpointId` authentication (`iroh 1.7`) with Android JNI DNS64 integration.
  2. **Signaling, Identity, Chat & Key Exchange**: `signalapp/libsignal` (`v0.110.0`) **PQXDH** (X25519 + ML-KEM/Kyber1024), **Double Ratchet**, **SPQR** post-quantum healing, **Signal Safety Numbers** (60-digit + scannable QR), and QUIC↔Signal HMAC-SHA256 channel binding.
  3. **Real-Time Media Frames**: **RFC 9605 SFrame** (`AES-256-GCM` + HKDF-SHA512 + 256-frame replay window) keyed & rotated via `libsignal` over **Media over QUIC (`moq-lite-07`)**.
- **Serverless E2EE Messaging, Group Chat & Async Voice Notes**:
  - 1:1 and **serverless group chats** via pairwise Signal PQXDH fan-out with automatic roster recovery and a durable SQLCipher **`pending_deliveries`** offline queue that flushes automatically on reconnect.
  - Mono 24 kHz / 32 kbps AAC-LC **voice notes** with live waveform recording and inline playback.
- **Configurable Photo Quality, EXIF Stripping & Resumable 100 MB Chunked E2EE File Transfer**:
  - Configurable default photo quality (**Standard** 1600 px / 85%, **HD** 2560 px / 92%, **Original** uncompressed) with 1-tap per-photo override chips, EXIF orientation correction, lossless JPEG EXIF/GPS/IPTC/COM metadata stripping, and **advisory peer quality preference hints**.
  - Attachments `≤ 4 MiB` travel inline; files `> 4 MiB` up to **100 MiB** use streaming **256 KiB AES-256-GCM chunked encryption** (`filesDir/e2ee_blobs/`) pulled on demand or per Wi-Fi/Cellular auto-download thresholds over dedicated Iroh QUIC ALPN **`/kybercall/file/1`** (`KCFT` v1) with HMAC authentication, O(1) seek chunk resume, and full-file SHA-256 verification.
  - Explicit **Save to Gallery / Downloads** (`MediaStore`) and automatic forensic shredding of temporary export caches.
- **Device Security, Biometrics & Forensic Self-Destruct**:
  - Android Keystore (**StrongBox / TEE**) hardware-wrapped SQLCipher vault (pure-Rust AES-256-CBC/PBKDF2 crypto provider, zero OpenSSL/Perl).
  - **Biometric / Device Credential Lock** (`BiometricPrompt`), configurable auto-lock timer, **`FLAG_SECURE`** screenshot/recents shield, and **Self-Destruct Wipe** (manual `WIPE`, failed-unlock threshold, and dead-man inactivity switch) performing 2-pass `SecureRandom` + zero `fsync` shredding across vault, blobs, caches, logs, and Keystore keys.
- **Shared Cross-Platform Rust Core & Native Android UI**:
  - `rust/` (`kybercall-crypto`, `kybercall-storage`, `kybercall-signaling`, `kybercall-media`, `kybercall-core`, `kybercall-ffi` via UniFFI 0.33 + JNI) ready for future iOS/Desktop clients.
  - Native 64-bit Android (`minSdk 26`, `arm64-v8a` + `x86_64`, **16 KB ELF page alignment**): Jetpack Compose Material 3 Modern Glass UI, customizable accents/wallpapers, **OLED Pitch-Black Energy Saver**, live mid-call H.264 quality/filter/exposure controls, video call screen-awake/lockscreen handoff, unified rolling `[Rust]` + `[Android]` Developer Logs, and built-in **Everyday & Technical How-To Guides**.

## Quick Start

```bash
# 1. Verify / install Android NDK, 64-bit Rust Android targets, and cargo-ndk
./scripts/setup-android-env.sh

# 2. Run Rust cryptographic, storage, signaling, media, and live 2-peer integration tests
cargo test --manifest-path rust/Cargo.toml --workspace

# 3. Build Android 64-bit APK & run JVM tests + Lint (compiles Rust via cargo-ndk & generates UniFFI Kotlin)
./android/gradlew -p android testDebugUnitTest lintDebug assembleDebug

# 4. Verify 16 KB ELF page-size alignment for Google Play Android 15+ compliance
./scripts/verify-16kb-alignment.sh
```

## Documentation

- [docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) — Complete architecture guide with Mermaid diagrams & flowcharts covering session setup, 3-layer encryption, serverless groups & offline queue, chunked E2EE file transfer (`/kybercall/file/1`), photo quality/peer hints, biometric lock & self-destruct, Iroh relays & NAT hole-punching, and every network connection option.
- [docs/PROTOCOL.md](docs/PROTOCOL.md) — Three-layer cryptographic design, channel binding, wire framing (`/kybercall/ctrl/1`, `moq-lite-07`, `/kybercall/file/1`), group fan-out, and serverless prekey lifecycle.
- [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md) — Threat mitigations, CVE-2026-113380 teardown hardening, EXIF/cache hygiene, forensic self-destruct, and explicit P2P trade-offs.

## Project Info & License

- **Android Application ID**: `net.felicianoej.kybercall`
- **Website**: https://www.felicianoej.net/
- **License**: Copyright (C) 2026 Kybercall Contributors. Licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0-only)** — see [LICENSE](LICENSE).
