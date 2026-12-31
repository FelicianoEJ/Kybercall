# Contributing to Kybercall

Thank you for helping build truly serverless, post-quantum, zero-backdoor peer-to-peer communication! Whether you are fixing a Rust bug, polishing Jetpack Compose UI, improving documentation, auditing cryptography, or reporting a tricky cellular NAT issue, contributions are warmly welcomed.

> **Before contributing, please read [VALUES.md](VALUES.md) and [SECURITY.md](SECURITY.md).**  
> Contributions that weaken cryptography, add telemetry/analytics/Firebase, hardcode mandatory third-party servers, or introduce backdoors/escrow will not be merged.

---

## 1. Reporting Bugs

### Security Vulnerabilities
**Do NOT open a public GitHub issue for security bugs.** Follow [SECURITY.md](SECURITY.md) to submit a private vulnerability report.

### Non-Security Bugs
Open a bug report using the [Bug Report form](https://github.com/FelicianoEJ/Kybercall/issues/new?template=bug_report.yml) and include:
1. **App Version & Build**: `versionName` / `versionCode` (or commit SHA) and ABI (`arm64-v8a` / `x86_64`).
2. **Device & Network Setup**: Android OS version, device model, and network topology (e.g., *5G Cellular ↔ Home Wi-Fi*, *Same LAN*, active Relay Policy).
3. **Steps to Reproduce**: Exact steps + expected vs. actual behavior.
4. **Redacted Developer Logs (Highly Helpful!)**:
   - Open **Settings → Developer → Developer Logs** inside Kybercall, set level to `Debug` (if reproducing a dial/media issue), reproduce the bug, and export/copy the relevant lines.
   - **Privacy Reminder**: Before posting logs or network profiles publicly, **never** include raw `Iroh Services API Keys`, static `Bearer` tokens, private custom HTTP headers, or personal `kybercall://` ContactCards! Use Kybercall's default **Redacted** profile export when sharing a `kybercall-net://` config.

---

## 2. Suggesting Features

Open a [Feature Request](https://github.com/FelicianoEJ/Kybercall/issues/new?template=feature_request.yml). The best proposals explain:
- What real user problem it solves,
- How it works **without** introducing a central server or breaking end-to-end encryption, and
- Any privacy, battery, or threat-model trade-offs.

---

## 3. Development Setup

### Prerequisites
- **Rust** (stable toolchain) + Android 64-bit targets (`aarch64-linux-android`, `x86_64-linux-android`) + `cargo-ndk`
- **JDK 21** (or JDK 17+)
- **Android SDK** (`compileSdk 36`, `build-tools 35.0.0`, **NDK `28.2.13676358`**)
- **`protoc`** (Protocol Buffers compiler — no OpenSSL or Perl required!)

Run the automated setup check:
```bash
./scripts/setup-android-env.sh
```

### Repository Structure
| Path | Responsibility |
| :--- | :--- |
| `rust/kybercall-crypto` | `libsignal` v0.110.0 identity/PQXDH/Safety Numbers, RFC 9605 SFrame media cipher, 256 KiB AES-256-GCM chunked file cipher |
| `rust/kybercall-storage` | Pure-Rust SQLCipher crypto provider, encrypted vault schema, contacts, chats, groups, offline queue, `file_transfers` |
| `rust/kybercall-signaling` | Protobuf (`kybercall.proto`), Iroh 1.7 QUIC endpoint, RCAN relay auth, Pkarr/mDNS discovery, Nostr/WebSocket signaling |
| `rust/kybercall-media` | Media over QUIC (`moq-lite-07`) encrypted audio/video broadcast sessions |
| `rust/kybercall-core` | Call FSM, CVE-2026-113380 teardown, 1:1 & pairwise group chat engine, `/kybercall/file/1` streaming server/client |
| `rust/kybercall-ffi` | UniFFI 0.33 bindings + Android DNS64 JNI export (`libkybercall_ffi.so`) |
| `android/app` | Native 64-bit Kotlin + Jetpack Compose Material 3 Android client (`net.felicianoej.kybercall`) |
| `docs/` | Architecture (`HOW_IT_WORKS.md`), wire spec (`PROTOCOL.md`), and `THREAT_MODEL.md` |

---

## 4. Verification Checklist (Required Before Opening a PR)

Every pull request must pass **all** checks cleanly with zero warnings/errors:

```bash
# 1. Rust unit & live 2-peer integration tests
cargo test --manifest-path rust/Cargo.toml --workspace

# 2. Rust Clippy (zero warnings enforced)
cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings

# 3. Android JVM unit tests, Lint, and 64-bit APK build (recompiles Rust + UniFFI)
./android/gradlew -p android testDebugUnitTest lintDebug assembleDebug -Pkybercall.abis=arm64-v8a -Pkybercall.rustRelease=true

# 4. 16 KB ELF page-size alignment verification (Android 15+ requirement)
./scripts/verify-16kb-alignment.sh
```

> **Tip for fast Android UI iteration** (when you haven't modified any Rust code): append `-Pkybercall.skipRustBuild=true` after your first full build.

---

## 5. Pull Request Guidelines

- Fork the repository and create a descriptive feature/fix branch from `main`.
- Keep PRs focused — split unrelated refactors from feature or protocol changes.
- Add or update unit tests (Rust tests in `rust/kybercall-*` and/or JVM tests in `KybercallAndroidLogicTest.kt`) for every logic or protocol change.
- Update `docs/PROTOCOL.md`, `docs/HOW_IT_WORKS.md`, `docs/THREAT_MODEL.md`, and in-app `GuidesScreen.kt` whenever user-facing behavior or wire formats change.
- **No binary bloat**: Never commit `.apk`, `.so`, or build artifacts to `main`.

---

## 6. Automated Releases & Optional Android Keystore Signing

Pushing a semantic version tag (`git tag -a v1.2.0 -m "Kybercall v1.2.0" && git push origin v1.2.0`) — or running **Actions → Build & Publish Release → Run workflow** — automatically:
1. Runs the full Rust test suite and Clippy (`-D warnings`).
2. Builds verified `arm64-v8a` and `x86_64` APKs in parallel (with release-optimized Rust, Android JVM unit tests, Lint, `apksigner verify`, and 16 KB ELF alignment verification).
3. Uploads both APKs, per-ABI `.sha256` files, and `SHA256SUMS.txt` directly as GitHub Release assets.

### Optional Release Keystore Secrets
Without repository secrets, the release workflow builds verified debug-signed APKs (with release Rust). To switch automatically to production release signing, configure these 4 GitHub Actions secrets under **Settings → Secrets and variables → Actions**:
- `KYBERCALL_KEYSTORE_BASE64` — `base64 -w0 kybercall-release.jks`
- `KYBERCALL_KEYSTORE_PASSWORD`
- `KYBERCALL_KEY_ALIAS`
- `KYBERCALL_KEY_PASSWORD`

---

## 7. Licensing

By submitting a contribution to Kybercall, you agree that your contribution will be licensed under the project's **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** as stated in [LICENSE](LICENSE).
