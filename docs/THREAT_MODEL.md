# Kybercall Threat Model & Security Guarantees

## Protected Assets & Guarantees

| Threat | Mitigation in Kybercall |
| :--- | :--- |
| Passive network eavesdropping (ISP, Wi-Fi, public relay) | Triple protection: Iroh QUIC ML-KEM TLS 1.3 + `libsignal` PQXDH/Double Ratchet/SPQR + RFC 9605 SFrame AES-256-GCM per media frame |
| "Harvest now, decrypt later" quantum adversary | Post-quantum PQXDH (X25519 + ML-KEM/Kyber1024) initial key exchange + Signal SPQR post-quantum ratchet healing + ML-KEM QUIC TLS 1.3 |
| Active MITM / Key substitution on relay or DHT | Signal Safety Numbers (60-digit + QR verification) + `UntrustedIdentity` hard block + QUIC↔Signal HMAC-SHA256 channel binding MAC |
| Unauthorized pull or tampering of large chunked files (`/kybercall/file/1`) | Per-chunk AES-256-GCM with XOR-derived nonces & chunk/transfer-bound AAD + full-file SHA-256 verification + `HMAC-SHA256(file_key, ...)` pull MAC + EndpointId contact/group authorization check |
| Accidental photo GPS / camera metadata leakage | EXIF orientation normalized & metadata stripped by default on Standard/HD re-encodes, and stripped losslessly (`APP1`/`APP13`/`COM`) via `JpegExifStripper` on Original JPEGs while preserving pixel data & ICC color profiles |
| Plaintext attachment leakage on shared storage / cache | All attachments stay encrypted inside SQLCipher or `filesDir/e2ee_blobs/*.enc` (never indexed by Android MediaStore unless the user taps **Save to Gallery/Downloads**); temporary `cache/attachments/` & `cache/staging/` files are auto-shredded on lock/background and on demand |
| Device theft / casual access / shoulder surfing | AndroidX `BiometricPrompt` lock (with configurable auto-lock timer) + `WindowManager.LayoutParams.FLAG_SECURE` blocking screenshots and Android Recents previews |
| Offline disk forensics / device seizure | SQLCipher AES-256 database + AES-256-GCM chunk blobs; DB key wrapped in Android Keystore (StrongBox / TEE) and zeroized on heap after open; **Self-Destruct Wipe** (manual `WIPE`, failed-unlock limit, and dead-man inactivity timer) executes 2-pass `SecureRandom` + zero overwrite with `fsync()` across vault, blobs, caches, voice buffers, wallpapers, and logs, then deletes the Keystore KEK |
| Malicious peer keeping mic/camera open after hangup (CVE-2026-113380 class) | Out-of-band lock-free `AtomicBool` termination flag + `CancellationToken` that bypasses FSM queues and immediately halts local capture hardware synchronously before network hangup |
| Relay API secret exposure | `IrohServicesApiKey` secrets never leave the device; Kybercall mints EndpointId-scoped RCAN capability tokens locally and redacts relay secrets & sensitive HTTP headers by default on `kybercall-net://` profile exports |
| Relay social-graph logging on Nostr signaling | Ephemeral one-time Nostr signing keys per envelope + rotating hourly blinded rendezvous tags derived via HKDF |
| Central server compromise or shutdown | Zero custom backend servers required; all relays and discovery providers are user-configurable and hot-swappable inside the app; groups use pairwise P2P Signal fan-out |

## Explicit Limitations & Trade-Offs

1. **Direct IP Visibility**: During direct UDP hole-punching, peers see each other's public IP address. Users who need IP privacy against peers can enable **Force Relay Only** in their active `NetworkProfile` (trading direct P2P latency for relay hops) and optionally route signaling over a Tor/Orbot SOCKS5 proxy.
2. **Android Background Wake-Up & Offline Large-File Pulls**: Without Google FCM or a central push server, Android Doze throttles idle background sockets. Users choose between **Always-Reachable Mode** (persistent Foreground Service) and **Power-Saving Mode**. Small messages/voice notes queue in SQLCipher `pending_deliveries` and flush automatically on reconnect; large chunked files (`> 4 MiB`) pull directly from the sender's encrypted blob store when the sender is reachable (and resume cleanly from the last verified chunk).
3. **Flash Wear-Leveling Caveat on Forensic Shredding**: Modern UFS/eMMC flash controllers perform hardware wear-leveling, so overwriting files in-place cannot guarantee physical NAND block erasure on its own. Kybercall therefore combines 2-pass `fsync` shredding **with cryptographic erasure** — destroying the hardware-backed Android Keystore KEK (`net.felicianoej.kybercall.vault.kek.v1`), rendering any residual encrypted SQLCipher or `e2ee_blobs` pages cryptographically unrecoverable.
4. **Endpoint Compromise**: Like all E2EE apps, Kybercall cannot protect plaintext audio/video/files if the OS kernel or device itself is compromised with spyware.
5. **Licensing**: Because Kybercall links `signalapp/libsignal`, the project is licensed under **GNU AGPLv3** (see `LICENSE`).
