# Kybercall Values & Non-Negotiable Principles

Every architectural decision in Kybercall flows from six non-negotiable commitments. If a feature or pull request conflicts with any principle below, **it will be rejected — no exceptions**.

---

## 1. Zero Tolerance for Backdoors

- **No master keys.** No "lawful intercept" endpoints. No silent key escrow. No hidden admin roles. No client-side scanning (CSS) hooks. No weakened RNGs or downgradeable cipher suites.
- Encryption is either **end-to-end between the devices you verified** or it is theater. We do not build theater.
- Because Kybercall is licensed under **GNU AGPL-3.0-only**, every byte of cryptographic code, signaling logic, and Android UI is open for anyone to inspect, reproduce, fork, and verify.

---

## 2. Privacy Is the Default, Not an Upsell

- **No phone number. No email. No account.** Pairing happens directly via cryptographic ContactCards (`kybercall://`) and is verified out-of-band with 60-digit / QR **Signal Safety Numbers**.
- **Zero telemetry, zero analytics, zero ad SDKs, zero Firebase.** Not even "anonymized usage metrics."
- **Metadata hygiene by default**: Outgoing photos strip GPS/EXIF metadata automatically (even losslessly on uncompressed Original JPEGs), received media stays inside encrypted storage unless you explicitly export it, temporary export caches auto-shred on lock/background, and `FLAG_SECURE` shields your screen from screenshots and Android Recents previews.

---

## 3. Defense-in-Depth & Post-Quantum Readiness

We assume networks are hostile, relays are untrusted, and today's encrypted traffic may be harvested for tomorrow's quantum computers:
1. **Transport**: Iroh 1.7 QUIC with post-quantum ML-KEM TLS 1.3 and mutual Ed25519 `EndpointId` authentication.
2. **Identity, Control & Messaging**: `signalapp/libsignal` (`v0.110.0`) **PQXDH** (X25519 + ML-KEM/Kyber-1024) + **Double Ratchet** + **SPQR** post-quantum healing + QUIC↔Signal HMAC-SHA256 channel binding.
3. **Media & Large Files**: **RFC 9605 SFrame** (`AES-256-GCM`) per audio/video frame with mid-call key rotation, and **256 KiB AES-256-GCM** chunked encryption with full-file SHA-256 integrity for files up to 100 MiB.
4. **Hardware At-Rest Custody**: Pure-Rust SQLCipher AES-256 vault wrapped by Android Keystore (**StrongBox / TEE**), protected by biometric lock and immediate **Self-Destruct** cryptographic erasure.

---

## 4. Zero Central Servers, Zero Lock-In

- **No single point of failure, censorship, or shutdown.** Kybercall builds and runs cleanly with **zero** configured servers (LAN/mDNS + direct IP).
- **You own the pipes.** Add, probe, share (with secrets redacted by default), or hot-swap your own Iroh relays, Pkarr publishers, Nostr/WebSocket signaling relays, Force-Relay privacy mode, or Tor/Orbot SOCKS5 proxies at runtime — without rebuilding the app or asking anyone's permission.
- **No silent downgrade when a peer is offline or a key changes.** Unexpected identity key changes hard-block calls (`UntrustedIdentity`), and hanging up kills your microphone and camera synchronously before touching the network (CVE-2026-113380 hardening).

---

## 5. Sovereignty Over Your Device & Media

- **Your quality, your bandwidth, your storage.** Send compressed Standard/HD photos or 100% uncompressed Original files up to 100 MiB, advertise your preferred incoming photo quality to friends, and cap Wi-Fi vs. Cellular auto-downloads down to "Always ask."
- **Your kill switch.** Manual `WIPE`, failed-unlock thresholds, and dead-man inactivity timers put emergency erasure strictly in your hands.

---

## 6. Honest Engineering Over Hype

- We explicitly document **what Kybercall cannot protect against** (direct P2P IP visibility without Force-Relay, Android Doze background trade-offs without FCM, flash wear-leveling physics, and compromised OS kernels) in [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md).
- Real security respects users enough to tell them the truth about trade-offs instead of hiding behind marketing badges.
