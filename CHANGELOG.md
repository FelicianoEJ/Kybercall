# Changelog

All notable changes to **Kybercall** (`net.felicianoej.kybercall`) are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

---

## [1.2.0] - 2026-12-31

### Added
- **Official Release APK Code Signing**: Dedicated 20-year RSA-4096 `Kybercall Code Signing` certificate (valid through Dec 25, 2046) with public SHA-256 fingerprint published in `README.md` and `SECURITY.md` for independent verification (`apksigner verify --print-certs`).
- **Offline Embedded Legal & Policy Viewer**: Bundled [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md), [`TERMS_OF_USE.md`](TERMS_OF_USE.md), [`VALUES.md`](VALUES.md), and [`SECURITY.md`](SECURITY.md) directly into the APK via Gradle `syncLegalAssets`, viewable offline in **Settings → About, Privacy & Legal** and from **Onboarding**.
- **Kybercall Quantum Hex Call Brand Identity**: Redesigned full Android Adaptive Icon (`background`, `foreground`, and Android 13+ Material You `monochrome` layers), dedicated 24 dp transparent status-bar notification icon, in-app `KybercallLogoBadge` across Onboarding/Contacts/Lock/Settings, and canonical SVG/PNG + social preview assets (`docs/assets/`).
- **Automated CI & Release Pipelines**: Added GitHub Actions workflows for Rust tests + zero-warning Clippy, Android ARM64 unit tests + Lint + 16 KB ELF alignment checks (`.github/workflows/ci.yml`), and multi-ABI (`arm64-v8a`, `x86_64`) verified APK publishing with `SHA256SUMS.txt` (`.github/workflows/release.yml`), upgraded to `actions/checkout@v7` for Git SHA-256 repository compatibility.
- **Public Community & Governance Docs**: Added `PRIVACY_POLICY.md`, `TERMS_OF_USE.md`, `VALUES.md`, `SECURITY.md`, `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `CHANGELOG.md`, GitHub issue/PR templates, and `.github/dependabot.yml`.

---

## [1.1.0] - 2026-12-30

### Changed
- **Rebranded to Kybercall (`net.felicianoej.kybercall`)**: Completed full repository, Rust crate (`kybercall-*`), Protobuf (`kybercall.v1`), URI scheme (`kybercall://`, `kybercall-net://`), QUIC ALPN (`/kybercall/ctrl/1`, `/kybercall/file/1`), Keystore alias, MediaStore folder, and documentation rename from initial prototype name.

### Added
- **Configurable Photo Quality, Lossless EXIF Stripping & Peer Preferences**:
  - Configurable default photo presets (**Standard** 1600 px / 85%, **HD** 2560 px / 92%, **Original** uncompressed up to 100 MiB) with 1-tap per-photo quality chips in chat.
  - Automatic EXIF orientation normalization and lossless JPEG EXIF/GPS/IPTC/COM segment stripping (`JpegExifStripper`) so uncompressed originals stay pixel-identical without leaking location or camera metadata.
  - Advisory peer media quality preference hints advertised over encrypted `ChatEnvelope` messages.
- **Resumable 100 MiB Chunked E2EE File Transfers (`/kybercall/file/1`, `KCFT` v1)**:
  - Files `> 4 MiB` up to `100 MiB` use streaming 256 KiB AES-256-GCM encrypted chunks stored in app-private `filesDir/e2ee_blobs/`, pulled on demand or per configurable Wi-Fi / Cellular auto-download ceilings with HMAC-authenticated chunk requests, O(1) seek resume, and full-file SHA-256 verification.
  - Explicit **Save to Gallery / Downloads** (`MediaStore` → `Pictures/Kybercall` & `Downloads/Kybercall`) with automatic forensic shredding of temporary share/export cache files.
- **Serverless Group Chat & Asynchronous Voice Notes**:
  - Pairwise Signal PQXDH fan-out group chats with automatic roster recovery and durable SQLCipher `pending_deliveries` offline queue.
  - Mono 24 kHz / 32 kbps AAC-LC voice notes with live waveform capture and inline playback.
- **Device Security, Biometrics & Forensic Self-Destruct (`WIPE`)**:
  - `BiometricPrompt` + Device Credential App Lock with configurable auto-lock timeout and `FLAG_SECURE` screenshot/recents protection.
  - Manual `WIPE`, failed-unlock wipe threshold, and dead-man inactivity self-destruct performing 2-pass `SecureRandom` + zero `fsync` erasure of SQLCipher vault, `e2ee_blobs/`, caches, logs, and Android Keystore keys.
- **Video Call Screen-Awake & Lockscreen Handoff**: Keeps active video calls awake reliably for both caller and callee and restores lockscreen flags cleanly on hangup.
- **Built-In Everyday & Technical How-To Guides**: Offline dual-track configuration guides inside **Settings → Guides**.

---

## [1.0.0] - 2026-12-30

### Added
- **Initial Serverless P2P E2EE Voice, Video & Messaging Release**:
  - Three-layer cryptographic stack: Iroh QUIC (`iroh 1.7`) ML-KEM TLS 1.3 transport, `signalapp/libsignal` (`v0.110.0`) PQXDH (X25519 + ML-KEM/Kyber-1024) + Double Ratchet + SPQR + 60-digit Safety Numbers + QUIC↔Signal HMAC channel binding, and RFC 9605 SFrame (`AES-256-GCM`) over Media over QUIC (`moq-lite-07`).
  - Zero-Server default boot (direct IP + LAN mDNS) with runtime-configurable, hot-reloadable Iroh relays (including RCAN API keys, Bearer tokens, and custom QAD ports), Nostr/WebSocket signaling relays, Mainline DHT/Pkarr discovery, Force-Relay IP-privacy mode, and SOCKS5 proxy support (`kybercall-net://` QR/JSON profiles).
  - Pure-Rust SQLCipher AES-256-CBC/PBKDF2 crypto provider wrapped by Android Keystore StrongBox/TEE (zero OpenSSL/Perl dependency).
  - Hardware H.264 video calling with live mid-call quality/exposure/tint controls, auto-hiding HUD, PiP preview bounds clamping, and unified `[Rust]` + `[Android]` rolling Developer Logs.
  - Material 3 Modern Glass UI with customizable accents, wallpapers, and OLED Pitch-Black energy-saving mode.
  - 64-bit Android build (`minSdk 26`, `arm64-v8a` + `x86_64`) with verified 16 KB ELF page alignment and foreground P2P reachability listener notifications without FCM.
