# Kybercall Roadmap & Multi-Platform Plans

Because **Kybercall**'s entire cryptographic, storage, networking, and media-framing core already lives in cross-platform pure Rust ([`rust/`](rust/)) with UniFFI 0.33 bindings (`kybercall-ffi`) and **zero OpenSSL/Perl dependencies**, roughly **75–80% of the hardest engineering is already portable** across desktop and mobile platforms.

What remains per target platform is the native UI shell, hardware media capture/codecs, OS keystore integration, and background/call plumbing.

---

## Multi-Platform Porting Overview

| Target | Estimated Effort | Reusable As-Is | Platform-Specific Work Required |
| :--- | :--- | :--- | :--- |
| **Android (`arm64-v8a` / `x86_64`)** | **Shipped (`v1.2.0`)** | Full Rust workspace (`kybercall-core`, `libsignal` PQXDH/SPQR, pure-Rust SQLCipher, Iroh QUIC/mDNS/relays, RFC 9605 SFrame/MoQ, `/kybercall/file/1`) | Active flagship target — ongoing hardening & distribution polish |
| **Linux Desktop** *(Ubuntu / Fedora / Arch, Flatpak / AppImage)* | **Easiest (~1–2 weeks)** | Entire Rust workspace already compiles and passes `cargo test --workspace` natively on Linux today | Shared desktop UI shell (Tauri, Slint, or Iced), audio via PipeWire/CPAL, camera via V4L2/PipeWire + VA-API/OpenH264 H.264, `libsecret`/Keyring vault key wrapper, D-Bus notifications (no background Doze limits) |
| **Windows Desktop** *(Win 10/11 `x64` / `ARM64`)* | **Moderate (~2–3 weeks)** | Entire Rust workspace compiles natively on Windows with zero OpenSSL/Perl dependencies | Shared desktop UI shell (Tauri/Slint/Iced or WinUI 3), WASAPI audio + AEC, Media Foundation camera & hardware H.264 encoder/decoder, Windows DPAPI / Credential Manager vault key wrapper, WinRT toast notifications, code-signed MSIX installer |
| **iOS** *(iPhone / iPad)* | **Hardest (~3–5 weeks)** | Entire Rust core cross-compiles to `aarch64-apple-ios`, and UniFFI 0.33 generates native Swift bindings directly from `kybercall-ffi` into an `XCFramework` | SwiftUI app shell, CallKit + `AVAudioSession` + `AVCaptureSession` + VideoToolbox H.264, iOS Keychain / Secure Enclave vault key wrapper, and background reachability architecture (iOS suspends background QUIC sockets within ~30 s, requiring either active/foreground mode or an opt-in self-hostable PushKit VoIP wake relay) |

> **Architecture note:** Building one shared desktop UI shell (e.g., **Tauri**, **Slint**, or **Iced**) directly over `kybercall-core` covers **Linux + Windows (+ macOS)** without maintaining separate desktop frontends, while **iOS** is best served by a native **SwiftUI + CallKit** shell over UniFFI's Swift generator.

---

## Planned Milestones

### 1. Android `v1.3.0` — Polish & Distribution
- [ ] Enable R8 minification & add verified UniFFI / JNA / SQLCipher ProGuard keep rules (`android/app/proguard-rules.pro`)
- [ ] Add F-Droid / IzzyOnDroid reproducible build metadata
- [ ] Add real Android app screenshots (Modern Glass UI, OLED Pitch-Black mode, Chat, Active Video Call, Network Connections) to [`README.md`](README.md)

### 2. Linux Desktop Client
- [ ] Choose and scaffold a shared desktop UI shell over `kybercall-core` (Tauri / Slint / Iced)
- [ ] Audio & video media pipeline: PipeWire / CPAL audio + V4L2 / PipeWire camera + VA-API / OpenH264 H.264 codec integration
- [ ] OS vault key wrapping via `libsecret` / FreeDesktop Secret Service & desktop D-Bus notifications
- [ ] Automated Flatpak & AppImage CI build + release packaging

### 3. Windows Desktop Client
- [ ] WASAPI audio capture/playback with acoustic echo cancellation (AEC)
- [ ] Media Foundation webcam capture & hardware H.264 encoder/decoder
- [ ] Vault KEK protection via Windows DPAPI / Credential Manager & WinRT toast notifications
- [ ] Code-signed MSIX / installer packaging & GitHub Actions release pipeline (`x64` & `ARM64`)

### 4. iOS Client (iPhone & iPad)
- [ ] Cross-compile `kybercall-ffi` to `aarch64-apple-ios` `XCFramework` with UniFFI 0.33 Swift bindings
- [ ] Native SwiftUI app shell & iOS Keychain / Secure Enclave vault key wrapping
- [ ] CallKit, `AVAudioSession`, `AVCaptureSession`, and VideoToolbox H.264 calling pipeline
- [ ] Zero-lock-in background reachability design (foreground P2P default + optional self-hostable PushKit VoIP wake relay)

---

## Want to Help?

Every milestone above is open to community contributions under **GNU AGPL-3.0-only** and our **[Values](VALUES.md)** (zero backdoors, zero central lock-in, zero telemetry). See **[CONTRIBUTING.md](CONTRIBUTING.md)** and **[GitHub Milestones](https://github.com/FelicianoEJ/Kybercall/milestones)** to get started!
