<p align="center">
  <img src="docs/assets/kybercall-logo.svg" alt="Kybercall Logo" width="120" height="120" />
</p>

<h1 align="center">Kybercall</h1>

<p align="center">
  <a href="https://github.com/FelicianoEJ/Kybercall/actions/workflows/ci.yml"><img src="https://github.com/FelicianoEJ/Kybercall/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://github.com/FelicianoEJ/Kybercall/releases"><img src="https://github.com/FelicianoEJ/Kybercall/actions/workflows/release.yml/badge.svg" alt="Release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-AGPL_v3-blue.svg" alt="License: AGPL v3" /></a>
</p>

**Kybercall** is an Android-first, serverless peer-to-peer (P2P) voice, video, messaging, group chat, and encrypted file transfer application secured end-to-end with [`signalapp/libsignal`](https://github.com/signalapp/libsignal) — with **zero central servers, zero phone numbers, zero telemetry, and zero tolerance for backdoors**.

> **[Download Latest Android APK (`v1.2.0`, `arm64-v8a` & `x86_64`)](https://github.com/FelicianoEJ/Kybercall/releases/latest)** · **[How Kybercall Works](docs/HOW_IT_WORKS.md)** · **[Our Values](VALUES.md)** · **[Privacy Policy](PRIVACY_POLICY.md)** · **[Security](SECURITY.md)**

---

## Why Kybercall? *(Because "Trust Us, Bro" Isn't a Cryptographic Primitive)*

Let's take an affectionate look at the modern messaging landscape:

- **"Give us your phone number, full contact book, and government-linked SIM so we can protect your *privacy*."**  
  Nothing screams *anonymous* quite like handing your entire social graph to a server on screen one. Kybercall needs no phone number, no email, and no account — just scan a QR code and compare a 60-digit Safety Number.
- **"End-to-end encrypted!\*"** *(\*Void where prohibited by cloud backups, AI chat assistants, link-preview scrapers, push notification metadata, ad-targeting graphs, and 43 third-party SDKs.)*  
  Kybercall encrypts with **three independent layers** (Iroh QUIC ML-KEM TLS 1.3 + `libsignal` PQXDH/Kyber-1024 + RFC 9605 SFrame) and ships with **zero** Firebase, **zero** analytics, and **zero** ad SDKs.
- **"Sorry, our central datacenter had a bad hair day, so you literally cannot call the person sitting three feet away on your own Wi-Fi."**  
  Kybercall boots in **`Zero-Server (LAN & Direct)`** mode with **zero hardcoded servers**. Need to cross cellular NAT? Hot-swap any public, community, or self-hosted Iroh relay, Nostr relay, or Tor SOCKS5 proxy right inside the app — zero rebuild required.
- **"Want to send a photo from your 50-megapixel camera? Best we can do is a 480p deep-fried potato — unless you subscribe to Ultra Platinum Nitro Max Plus for \$9.99/month."**  
  Kybercall lets *you* pick **Standard**, **HD**, or **100% Uncompressed Original** (up to **100 MiB** chunked E2EE transfers), strips your GPS/EXIF metadata losslessly so pixels stay untouched, and lets your friends advertise what quality *they* prefer — all for \$0.00/month.
- **"We promise we will never read your chats or lose your keys."**  
  Kybercall doesn't ask you to trust a promise. Your vault is wrapped in your phone's hardware **StrongBox / TEE Keystore**, locked behind biometrics + `FLAG_SECURE`, and armed with a real **Self-Destruct (`WIPE`)** button that forensically shreds your data and destroys the hardware key on command (or after too many failed unlocks / days of inactivity).

### The Completely Unbiased Comparison

| Feature | Typical "Big Tech" / Cloud Messenger | Kybercall (`net.felicianoej.kybercall`) |
| :--- | :--- | :--- |
| **Account / Phone Number Required** | Phone number, email, and your entire address book | **None.** Offline QR ContactCard (`kybercall://`) |
| **Central Server That Can Spy, Censor, or Go Down** | Mandatory | **None.** Direct P2P + user-controlled hot-swappable relays |
| **Post-Quantum Ready** | "On our 2029 roadmap" | **Today:** `libsignal` PQXDH (**ML-KEM/Kyber-1024**) + SPQR + ML-KEM QUIC TLS 1.3 |
| **Push / Telemetry / Trackers** | Firebase + analytics + crash telemetry | **Zero.** Not a single tracker or FCM token |
| **Photo Compression & File Limits** | Forced potato JPEG unless you pay monthly | **Standard / HD / Uncompressed Original** + lossless EXIF strip + **100 MiB** resumable E2EE chunks |
| **Panic / Emergency Erasure** | "Delete for me (still on our server for 90 days)" | **2-pass `fsync` Self-Destruct + Keystore KEK destruction** (manual, failed-unlock, or dead-man timer) |
| **Backdoors / Key Escrow** | "We comply with all lawful requests" | **Zero tolerance. Ever.** Open-source GNU AGPL-3.0-only |

---

## Our Values (Non-Negotiable)

Kybercall is built on **full user privacy, cryptographic defense-in-depth, and zero tolerance for backdoors**:

- **No Backdoors, Ever**: No master keys, no key escrow, no client-side scanning, no weakened crypto, and no silent telemetry.
- **Zero Central Servers / Zero Lock-In**: Runs with zero configured servers on LAN/direct IP; every relay, discovery service, or Tor proxy is under your control at runtime.
- **Radical Transparency**: Licensed under **GNU AGPL-3.0-only** — inspect every line of Rust and Kotlin yourself.
- **Honest Threat Modeling**: We tell you clearly what P2P protects and what trade-offs exist (see [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md)).

Read our full principles in **[VALUES.md](VALUES.md)** and our vulnerability disclosure policy in **[SECURITY.md](SECURITY.md)**.

---

## Architecture Highlights

- **Zero Custom Servers / Zero Build-Time Lock-In**: Runs out-of-the-box with zero configured relays (direct IP + local LAN mDNS) and lets users dynamically configure, health-probe, import/export (`kybercall-net://` QR/JSON with default secret redaction), and hot-reload custom **Iroh relays** (with optional **Iroh Services RCAN API keys**, static **Bearer tokens**, and custom **QAD UDP ports**), **Nostr (`wss://`) / WebSocket signaling relays**, **Mainline DHT / Pkarr publishers**, **Force-Relay IP-privacy mode**, and **SOCKS5 proxies** at runtime.
- **Three-Layer Cryptographic Defense-in-Depth**:
  1. **Transport**: Iroh QUIC + post-quantum ML-KEM TLS 1.3 mutual Ed25519 `EndpointId` authentication (`iroh 1.7`) with Android JNI DNS64 integration.
  2. **Signaling, Identity, Chat & Key Exchange**: `signalapp/libsignal` (`v0.110.0`) **PQXDH** (X25519 + ML-KEM/Kyber-1024), **Double Ratchet**, **SPQR** post-quantum healing, **Signal Safety Numbers** (60-digit + scannable QR), and QUIC↔Signal HMAC-SHA256 channel binding.
  3. **Real-Time Media Frames**: **RFC 9605 SFrame** (`AES-256-GCM` + HKDF-SHA512 + 256-frame replay window) keyed & rotated via `libsignal` over **Media over QUIC (`moq-lite-07`)**.
- **Serverless E2EE Messaging, Group Chat & Async Voice Notes**:
  - 1:1 and **serverless group chats** via pairwise Signal PQXDH fan-out with automatic roster recovery and a durable SQLCipher **`pending_deliveries`** offline queue that flushes automatically on reconnect.
  - Mono 24 kHz / 32 kbps AAC-LC **voice notes** with live waveform recording and inline playback.
- **Configurable Photo Quality, EXIF Stripping & Resumable 100 MiB Chunked E2EE File Transfer**:
  - Configurable default photo quality (**Standard** 1600 px / 85%, **HD** 2560 px / 92%, **Original** uncompressed) with 1-tap per-photo override chips, EXIF orientation correction, lossless JPEG EXIF/GPS/IPTC/COM metadata stripping, and **advisory peer quality preference hints**.
  - Attachments `≤ 4 MiB` travel inline; files `> 4 MiB` up to **100 MiB** use streaming **256 KiB AES-256-GCM chunked encryption** (`filesDir/e2ee_blobs/`) pulled on demand or per Wi-Fi/Cellular auto-download thresholds over dedicated Iroh QUIC ALPN **`/kybercall/file/1`** (`KCFT` v1) with HMAC authentication, O(1) seek chunk resume, and full-file SHA-256 verification.
  - Explicit **Save to Gallery / Downloads** (`MediaStore`) and automatic forensic shredding of temporary export caches.
- **Device Security, Biometrics & Forensic Self-Destruct**:
  - Android Keystore (**StrongBox / TEE**) hardware-wrapped SQLCipher vault (pure-Rust AES-256-CBC/PBKDF2 crypto provider, zero OpenSSL/Perl).
  - **Biometric / Device Credential Lock** (`BiometricPrompt`), configurable auto-lock timer, **`FLAG_SECURE`** screenshot/recents shield, and **Self-Destruct Wipe** (manual `WIPE`, failed-unlock threshold, and dead-man inactivity switch) performing 2-pass `SecureRandom` + zero `fsync` shredding across vault, blobs, caches, logs, and Keystore keys.
- **Shared Cross-Platform Rust Core & Native Android UI**:
  - `rust/` (`kybercall-crypto`, `kybercall-storage`, `kybercall-signaling`, `kybercall-media`, `kybercall-core`, `kybercall-ffi` via UniFFI 0.33 + JNI) ready for future iOS/Desktop clients.
  - Native 64-bit Android (`minSdk 26`, `arm64-v8a` + `x86_64`, **16 KB ELF page alignment**): Jetpack Compose Material 3 Modern Glass UI, customizable accents/wallpapers, **OLED Pitch-Black Energy Saver**, live mid-call H.264 quality/filter/exposure controls, video call screen-awake/lockscreen handoff, unified rolling `[Rust]` + `[Android]` Developer Logs, and built-in **Everyday & Technical How-To Guides**.

---

## Quick Start (Build From Source)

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

---

## Installing & Verifying APKs

Pre-built, 16 KB page-aligned Android APKs (`arm64-v8a` for phones/tablets and `x86_64` for emulators/Chromebooks) are published on **[GitHub Releases](https://github.com/FelicianoEJ/Kybercall/releases)**.

- **Automatic updates without Google Play:** You can track and auto-update Kybercall straight from GitHub Releases using **[Obtainium](https://obtainium.imranr.dev/)** by adding `https://github.com/FelicianoEJ/Kybercall`.
- **Verify integrity before installing:** Every automated GitHub Release includes `SHA256SUMS.txt` alongside the APKs:

```bash
# 1. Verify file checksum against the release's SHA256SUMS.txt
sha256sum -c SHA256SUMS.txt --ignore-missing

# 2. Verify the Android APK signing certificate matches the official fingerprint below
apksigner verify --print-certs --verbose kybercall-*-arm64-v8a.apk
```

**Official Release APK Signing Certificate (SHA-256, valid through Dec 2046):**
- `apksigner` hex: `d47dae4c5949e4cf1bb283494af54b9efa1441ff921709bb4b36a238659d743b`
- `keytool` colon: `D4:7D:AE:4C:59:49:E4:CF:1B:B2:83:49:4A:F5:4B:9E:FA:14:41:FF:92:17:09:BB:4B:36:A2:38:65:9D:74:3B`

---

## Roadmap & Multi-Platform Plans

Because ~75–80% of Kybercall lives in pure, zero-OpenSSL cross-platform Rust (`rust/kybercall-*` + UniFFI 0.33), future clients reuse the exact same `libsignal` PQXDH, SQLCipher, Iroh QUIC, SFrame/MoQ, and `/kybercall/file/1` core:

1. **Android `v1.3.0` — Polish & Distribution**: R8 minification keep rules, F-Droid / IzzyOnDroid reproducible metadata, and app screenshots.
2. **Linux Desktop Client**: Shared desktop UI shell over `kybercall-core`, PipeWire/CPAL audio, V4L2 + VA-API/OpenH264 video, `libsecret` vault key wrapping, Flatpak/AppImage.
3. **Windows Desktop Client**: Shared desktop UI shell, WASAPI + AEC audio, Media Foundation H.264, DPAPI / Credential Manager vault key, signed MSIX installer.
4. **iOS Client (iPhone & iPad)**: `aarch64-apple-ios` `XCFramework` + UniFFI Swift bindings, SwiftUI + CallKit + VideoToolbox, Secure Enclave Keychain, and zero-lock-in background reachability.

See **[ROADMAP.md](ROADMAP.md)** and **[GitHub Milestones](https://github.com/FelicianoEJ/Kybercall/milestones)** for the full breakdown.

---

## Documentation, Policies & Community

| Document | Purpose |
| :--- | :--- |
| [docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) | Complete architecture guide with Mermaid diagrams covering session setup, 3-layer crypto, groups, `/kybercall/file/1`, biometrics/self-destruct, relays & NAT traversal |
| [docs/PROTOCOL.md](docs/PROTOCOL.md) | Cryptographic design, channel binding, ALPN framing (`/kybercall/ctrl/1`, `moq-lite-07`, `/kybercall/file/1`), and serverless prekey lifecycle |
| [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md) | Security guarantees, CVE-2026-113380 teardown hardening, EXIF/cache hygiene, and explicit P2P trade-offs |
| [ROADMAP.md](ROADMAP.md) | Multi-platform porting roadmap (Linux Desktop, Windows Desktop, iOS) and Android `v1.3.0` plans |
| [VALUES.md](VALUES.md) | Our non-negotiable privacy, security, user-sovereignty, and zero-backdoor principles |
| [PRIVACY_POLICY.md](PRIVACY_POLICY.md) | Zero-collection privacy policy, local encrypted storage, permissions, and relay trade-offs (also embedded offline inside the app) |
| [TERMS_OF_USE.md](TERMS_OF_USE.md) | Open-source usage terms, no-911 emergency call notice, and serverless custody disclaimers (also embedded offline inside the app) |
| [SECURITY.md](SECURITY.md) | Private vulnerability reporting, official APK SHA-256 signing fingerprint, zero-backdoors pledge, and cryptographic audit scope |
| [CONTRIBUTING.md](CONTRIBUTING.md) | How to report bugs (with redacted logs), propose features, build locally, and open PRs |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | Community standards and reporting process (Contributor Covenant v2.1) |
| [CHANGELOG.md](CHANGELOG.md) | Version-by-version release history |

---

## Project Info & License

- **Android Application ID**: `net.felicianoej.kybercall`
- **Website**: https://www.felicianoej.net/
- **License**: Copyright (C) 2026 Kybercall Contributors. Licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0-only)** — see [LICENSE](LICENSE).
