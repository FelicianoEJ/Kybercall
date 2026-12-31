# Security Policy

## Zero-Tolerance No-Backdoors Guarantee

Kybercall has a **strict, zero-tolerance policy against backdoors, key escrow, master decryption keys, client-side scanning, covert telemetry, or intentional cryptographic weakening**. Any contribution attempting to weaken cryptographic guarantees, bypass Safety Number verification, exfiltrate user data/keys, or silently disable encryption will be immediately rejected and reported.

---

## Supported Versions

| Version | Supported | Notes |
| :--- | :--- | :--- |
| `1.2.x` (`net.felicianoej.kybercall`) | :white_check_mark: Active | Current officially signed release branch (`main`) |
| `1.0.x – 1.1.x` | :x: Superseded | Upgrade to signed `Kybercall v1.2.0+` |

---

## Official Release APK Signing Certificate

All official release APKs published from `FelicianoEJ/Kybercall` are signed with the dedicated **Kybercall Code Signing** RSA-4096 certificate (valid through **December 25, 2046**). Verify any downloaded APK before installing with `apksigner verify --print-certs --verbose <file>.apk`:

- **SHA-256 (`apksigner`)**: `d47dae4c5949e4cf1bb283494af54b9efa1441ff921709bb4b36a238659d743b`
- **SHA-256 (`keytool`)**: `D4:7D:AE:4C:59:49:E4:CF:1B:B2:83:49:4A:F5:4B:9E:FA:14:41:FF:92:17:09:BB:4B:36:A2:38:65:9D:74:3B`

---

## Reporting a Vulnerability Privately

**Please DO NOT report security vulnerabilities in public GitHub issues, discussions, or pull requests.**

To report a cryptographic flaw, protocol weakness, memory-safety bug, permission bypass, key/plaintext leak, or denial-of-service vulnerability responsibly:

1. **Preferred — GitHub Private Vulnerability Reporting**: Open a private advisory via **Security → Advisories → Report a vulnerability** on https://github.com/FelicianoEJ/Kybercall/security/advisories/new.
2. **Alternative Contact**: Reach out via https://www.felicianoej.net/ with **"Kybercall Security"** in the subject.

### What to Include
- Affected component (e.g., `kybercall-crypto`, `kybercall-core`, `/kybercall/file/1`, Android Keystore / Biometrics, media pipeline)
- Clear reproduction steps, proof-of-concept, or protocol transcript
- Impact assessment (what an attacker can read, forge, bypass, or crash)
- Commit hash or APK version (`versionName` / `versionCode`) and Android version/device

### What to Expect
- **Acknowledgment**: Within **72 hours**
- **Triage & Fix Plan**: Best-effort timeline shared privately once reproduced
- **Coordinated Disclosure**: Public advisory + credit (if you wish) once a patched release is available

---

## Cryptographic & Audit Scope

### In Scope
- Signal PQXDH / Double Ratchet / SPQR integration & `UntrustedIdentity` enforcement (`rust/kybercall-crypto`, `rust/kybercall-storage`)
- QUIC↔Signal HMAC-SHA256 channel binding and MoQ auth token verification
- RFC 9605 SFrame media framing, replay window, and mid-call key rotation (`rust/kybercall-media`)
- `/kybercall/file/1` (`KCFT` v1) chunk AEAD, nonce derivation, AAD binding, pull HMAC, and peer/group authorization
- Pure-Rust SQLCipher crypto provider (`sqlcipher_provider.rs`), Android Keystore KEK wrapping, Biometric lock bypasses, `FLAG_SECURE` leaks, EXIF stripping leaks, export cache shredding, and Self-Destruct completeness
- CVE-2026-113380 teardown guarantees (ensuring mic/camera stop synchronously on hangup)

### Known Trade-Offs (Documented in [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md))
- Direct P2P UDP hole-punching exposes IP addresses to paired peers unless **Force Relay Only** / Tor SOCKS5 is configured.
- Compromised OS kernels, rootkits, or physical keyloggers on an unlocked device are out of scope for any user-space E2EE app.
- Kybercall has **not** yet received a formal paid third-party cryptographic audit; independent community reviews and audits are strongly welcomed.
