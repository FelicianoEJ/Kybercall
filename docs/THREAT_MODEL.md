# Scytale Threat Model & Security Guarantees

## Protected Assets & Guarantees

| Threat | Mitigation in Scytale |
| :--- | :--- |
| Passive network eavesdropping (ISP, Wi-Fi, public relay) | Triple protection: Iroh QUIC TLS 1.3 + `libsignal` PQXDH/Double Ratchet/SPQR + RFC 9605 SFrame AES-256-GCM per media frame |
| "Harvest now, decrypt later" quantum adversary | Post-quantum PQXDH (X25519 + ML-KEM/Kyber1024) initial key exchange + Signal SPQR post-quantum ratchet healing |
| Active MITM / Key substitution on relay or DHT | Signal Safety Numbers (60-digit + QR verification) + `UntrustedIdentity` hard block + QUIC↔Signal channel binding MAC |
| Device theft / offline disk forensics | SQLCipher AES-256 database encryption; DB key wrapped in Android Keystore (StrongBox / TEE) and zeroized after load |
| Malicious peer keeping mic/camera open after hangup (CVE-2026-113380 class) | Out-of-band lock-free `AtomicBool` termination flag + `CancellationToken` that bypasses FSM queues and immediately halts local capture hardware within hard timeout |
| Relay social-graph logging on Nostr signaling | Ephemeral one-time Nostr signing keys per envelope + rotating hourly blinded rendezvous tags derived via HKDF |
| Central server compromise or shutdown | Zero custom backend servers required; all relays and discovery providers are user-configurable and hot-swappable inside the app |

## Explicit Limitations & Trade-Offs

1. **Direct IP Visibility**: During direct UDP hole-punching, peers see each other's public IP address. Users who need IP privacy against peers can enable **Force Relay Only** in their active `NetworkProfile` (trading direct P2P latency for relay hops) and optionally route signaling over a Tor/Orbot SOCKS5 proxy.
2. **Android Background Wake-Up**: Without Google FCM or a central push server, Android Doze throttles idle background sockets. Users choose between **Always-Reachable Mode** (persistent Foreground Service) and **Power-Saving Mode** (calls connect while the app is open or on LAN).
3. **Endpoint Compromise**: Like all E2EE apps, Scytale cannot protect plaintext audio/video if the OS kernel or device itself is compromised with spyware.
4. **Licensing**: Because Scytale links `signalapp/libsignal`, the project is licensed under **GNU AGPLv3** (see `LICENSE`).
