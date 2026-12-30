# How Scytale Works (v1.0.0)

This guide explains Scytale's end-to-end architecture, cryptographic layers, session and call establishment, how Iroh relays and NAT traversal work, and what every option in **Network Connections** does.

---

## Table of Contents

1. [High-Level System Architecture](#1-high-level-system-architecture)
2. [Device Identity, Encrypted Vault & Serverless Pairing](#2-device-identity-encrypted-vault--serverless-pairing)
3. [Three-Layer Encryption & Key Hierarchy](#3-three-layer-encryption--key-hierarchy)
4. [Call Establishment, Media Streaming & Hardened Hangup](#4-call-establishment-media-streaming--hardened-hangup)
5. [End-to-End Encrypted Chat & Attachments](#5-end-to-end-encrypted-chat--attachments)
6. [How Iroh Relays, NAT Traversal & Hole-Punching Work](#6-how-iroh-relays-nat-traversal--hole-punching-work)
7. [Complete Guide to Network Connection Options](#7-complete-guide-to-network-connection-options)
8. [Recommended Network Recipes](#8-recommended-network-recipes)

---

## 1. High-Level System Architecture

Scytale has **no central backend, no phone-number registration, no Google FCM push server, and no hardcoded relays**. Every Android phone runs the same shared Rust cryptographic and networking engine locally inside the app process.

```mermaid
flowchart TD
    subgraph Android["Android App Layer (Kotlin + Jetpack Compose)"]
        UI["Compose Material 3 UI (Contacts, Chat, Call, Network, Appearance, Logs)"]
        MediaHW["Hardware Media Pipelines (CameraX, MediaCodec H.264, AudioRecord/Track AEC)"]
        Telecom["Jetpack Core-Telecom & Foreground Services (CallStyle + Always-Reachable)"]
        Keystore["Android Keystore (StrongBox / TEE AES-256-GCM Key Wrapper)"]
        Repo["ScytaleRepository (StateFlows, ConnectivityManager, Lifecycle)"]
    end

    subgraph Bridge["Native Bridge (64-bit ARM64 / x86_64, 16 KB Aligned)"]
        JNI["ScytaleAndroidJni (Registers JavaVM + AppContext for Android DNS64)"]
        UniFFI["UniFFI 0.33 Bindings (libscytale_ffi.so)"]
    end

    subgraph Rust["Shared Rust Core Workspace"]
        Core["scytale-core (Call FSM, Chat Engine, Peer Dialer, Tracing Bridge)"]
        Crypto["scytale-crypto (libsignal v0.110 PQXDH, Double Ratchet, SPQR, RFC 9605 SFrame)"]
        Storage["scytale-storage (Pure-Rust SQLCipher AES-256 Vault, Profiles, Chat DB)"]
        Signaling["scytale-signaling (Iroh Endpoint, Relay Auth RCAN, Pkarr/mDNS, Nostr/WS)"]
        Media["scytale-media (Media over QUIC moq-lite-07, Audio/Video SFrame Tracks)"]
    end

    subgraph Net["Decentralized Transport & Optional Relays"]
        QUIC["Iroh 1.7 QUIC + ML-KEM TLS 1.3 (Direct UDP Hole-Punching)"]
        Relay["Optional Iroh Relays (Outbound HTTPS/WSS 443 + QAD UDP 7842)"]
        Discovery["Discovery (LAN mDNS / Pkarr HTTPS / DNS)"]
        Ring["Optional Signaling Relays (Nostr wss:// / Custom WebSocket)"]
    end

    UI --> Repo
    MediaHW <--> Repo
    Telecom <--> Repo
    Keystore --> Repo
    Repo --> JNI
    Repo <--> UniFFI
    JNI --> Signaling
    UniFFI <--> Core
    Core --> Crypto
    Core --> Storage
    Core --> Signaling
    Core --> Media
    Signaling <--> QUIC
    Media <--> QUIC
    QUIC <--> Relay
    Signaling <--> Discovery
    Signaling <--> Ring
```

### Key Architectural Principles
- **Local-First Security**: All identities, Signal sessions, chat history, attachments, and network profiles live in an encrypted **SQLCipher** database (`scytale_vault.sqlite`) using Scytale's pure-Rust RustCrypto AES-256-CBC/PBKDF2 provider (zero OpenSSL/Perl).
- **Hardware-Backed Vault Unlock**: The 32-byte database key is wrapped inside **Android Keystore (StrongBox or TEE)**, unwrapped only while opening SQLCipher, and immediately zeroized from JVM memory.
- **Zero Build-Time Server Lock-In**: The app ships with an empty relay list (`Zero-Server (LAN & Direct)`). Every relay, API key, discovery resolver, and signaling endpoint is configured and hot-reloaded at runtime without restarting.

---

## 2. Device Identity, Encrypted Vault & Serverless Pairing

Because there is no account server or central prekey directory, peers establish cryptographic trust directly via a **ContactCard** (`scytale://pair?v=1&d=<base64url>`).

```mermaid
flowchart LR
    subgraph Boot["1. First Launch Key Generation"]
        KS["Android Keystore (StrongBox / TEE)"] -->|"Unwraps 32B Key"| Vault["SQLCipher Vault (AES-256)"]
        Vault --> SigID["Signal IdentityKey (Curve25519) + SignedPreKey + Kyber-1024 PreKey"]
        Vault --> IrohID["Persistent Iroh Ed25519 Key (32B EndpointId)"]
    end

    subgraph Card["2. ContactCard Export (QR or Share Link)"]
        SigID --> URI["scytale://pair?v=1&d=..."]
        IrohID --> URI
        Hints["Active Relay URL Hints + Pair Tag Secret"] --> URI
    end

    subgraph Pair["3. Peer Import & Session Bootstrap"]
        URI -->|"Scan QR / Paste URI"| Parse["Verify Signatures & Save Contact"]
        Parse -->|"Full Offline Card"| PQXDH["Initialize Signal PQXDH Session Immediately (Offline)"]
        Parse -->|"Compact QR Card"| Pin["Pin Kyber-1024 SHA-256 Digest"]
        PQXDH --> Verify["Out-of-Band Verification (60-Digit / QR Signal Safety Number)"]
    end
```

### Full Offline Card vs. Compact QR Mode
| Mode | What It Embeds | Trade-Off |
| :--- | :--- | :--- |
| **Full Offline PQXDH Card** | Signal `IdentityKey`, `SignedPreKey` + signature, full **ML-KEM/Kyber-1024** post-quantum prekey + signature, Iroh `EndpointId`, `pair_tag_secret`, and active relay hints | Larger QR code, but initializes the full post-quantum Signal session immediately with **zero network access** |
| **Compact QR Mode** | Same identity + `SignedPreKey` + `EndpointId` + relay hints, plus a 32-byte **SHA-256 hash** pinning the Kyber-1024 prekey | Much smaller, easier-to-scan QR code |

### Safety Numbers & Identity Change Blocking
- Both peers compute identical **60-digit Signal Safety Numbers** (and a scannable binary QR fingerprint using `libsignal_protocol::Fingerprint`, version 2, 5,200 SHA-512 iterations).
- If a contact's cryptographic `IdentityKey` ever changes unexpectedly (for example, device reinstall or active MITM attempt), Scytale immediately transitions that contact to `IdentityChanged`, displays a prominent warning banner, and **hard-blocks calls** until the user explicitly re-verifies Safety Numbers.

---

## 3. Three-Layer Encryption & Key Hierarchy

Every voice and video call is protected by **three independent cryptographic layers** plus **Channel Binding** tying the transport identity to the Signal identity.

```mermaid
flowchart LR
    subgraph Raw["Plaintext on Device"]
        Voice["PCM16 / Opus Audio Frame"]
        Video["H.264 Video Frame (NALU)"]
        Ctrl["CallOffer / CallAnswer / Chat / Attachments"]
    end

    subgraph L3["Layer 3: RFC 9605 SFrame (Media Frames)"]
        HKDF["HKDF-SHA512 Domain Separation (scytale-sframe-audio-v1 / video-v1)"]
        SFrame["AES-256-GCM Per-Frame Encryption + KID + CTR Replay Protection (256 Window)"]
        Voice --> SFrame
        Video --> SFrame
        HKDF --> SFrame
    end

    subgraph L2["Layer 2: signalapp/libsignal v0.110.0"]
        Signal["PQXDH (X25519 + ML-KEM/Kyber-1024) + Double Ratchet + SPQR"]
        Ctrl --> Signal
        Signal -->|"Delivers 32B Per-Direction Media Secrets & Rotates Every 60s"| HKDF
    end

    subgraph L1["Layer 1: Iroh 1.7 QUIC + TLS 1.3"]
        TLS["Post-Quantum ML-KEM TLS 1.3 + Mutual Ed25519 EndpointId Auth"]
        SFrame -->|"moq-lite-07 Broadcasts"| TLS
        Signal -->|"/scytale/ctrl/1 WireEnvelope"| TLS
    end

    TLS -->|"Encrypted QUIC Datagrams (Direct UDP or Zero-Knowledge Relay)"| Wire["Untrusted Network / Relay"]
```

### Why Three Layers?
1. **Layer 1 — Transport (`iroh 1.7` QUIC + ML-KEM TLS 1.3)**: Encrypts all packet headers/streams on the wire and mutually authenticates both peers' 32-byte Ed25519 `EndpointId`s. Relays cannot read QUIC payloads.
2. **Layer 2 — Control, Chat & Key Exchange (`signalapp/libsignal v0.110.0`)**: Provides post-quantum initial key agreement (**PQXDH**), forward secrecy and post-compromise security (**Double Ratchet** + **SPQR**), and cryptographic authentication of every call offer, answer, media key rotation, hangup, text message, and attachment.
3. **Layer 3 — Real-Time Media Frames (RFC 9605 SFrame)**: Encrypts every individual audio and video frame with `AES_256_GCM_SHA512_128` *before* handing it to **Media over QUIC (`moq-lite-07`)**.
   - Caller and callee each generate an independent 32-byte `CallMediaSecret` (`tx_secret` / `rx_secret`).
   - Keys are domain-separated for audio (`scytale-sframe-audio-v1`) and video (`scytale-sframe-video-v1`).
   - Media keys can rotate seamlessly mid-call via `CallMediaKeyRotate` (with an incremented `KID` and a 3-second dual-key overlap window so in-flight frames decode without audio/video glitches).
   - A 256-frame sliding replay window drops duplicated or replayed media frames prior to decoding.

### QUIC ↔ Signal Channel Binding (Anti-MITM)
To guarantee that the remote Iroh transport peer is cryptographically bound to the Signal identity (preventing unknown-key-share or relay substitution attacks):
1. Caller includes a random 32-byte `offer_nonce` and `caller_iroh_endpoint_id` inside the `libsignal`-encrypted `CallOffer`.
2. Callee generates a 32-byte `answer_nonce` and computes:
   ```text
   binding_input = "scytale-channel-bind-v1"
                   || min(ep_a, ep_b) || max(ep_a, ep_b)
                   || call_id || offer_nonce || answer_nonce
   binding_mac   = HMAC-SHA256(answer_sframe_base_key, binding_input)
   ```
3. Callee sends `binding_mac` and `answer_nonce` inside the `libsignal`-encrypted `CallAnswer`.
4. Caller verifies both the QUIC connection's authenticated `EndpointId` and `binding_mac`. Any mismatch aborts the call immediately before media starts.

---

## 4. Call Establishment, Media Streaming & Hardened Hangup

### Step-by-Step 1:1 Call Flow

```mermaid
sequenceDiagram
    autonumber
    participant A as Caller (Device A - Cellular)
    participant Sig as Optional Nostr / WS Relay
    participant Rel as Iroh Relay (e.g. usw1-1)
    participant B as Callee (Device B - Home Wi-Fi)

    Note over A: 1. Generate call_id, tx_secret, offer_nonce, moq_auth_token
    Note over A: 2. Encrypt CallOffer via libsignal PQXDH / Double Ratchet

    opt Signaling Relay Configured
        A->>Sig: Publish Ephemeral Nostr Event (kind 21059, hourly HKDF blinded tag)
    end

    Note over A: 3. Wait up to 3s for local Home Relay readiness (if relays configured)
    Note over A: 4. Resolve peer EndpointAddr (card hints + profile relays + home relay + mDNS/Pkarr)

    A->>Rel: QUIC Control Dial (ALPN /scytale/ctrl/1, 20s timeout)
    Rel->>B: Forward encrypted QUIC packets to Device B EndpointId
    Note over A,B: Iroh concurrently attempts UDP hole-punching to upgrade to direct P2P

    A->>B: Send length-prefixed WireEnvelope (encrypted CallOffer)
    Note over B: Decrypt via libsignal, verify TrustState != IdentityChanged
    Note over B: Ring user via Android Core-Telecom / IncomingCallActivity

    B->>A: User Accepts -> Send encrypted CallAnswer (rx_secret + channel_binding_mac)
    Note over A: Verify remote EndpointId + HMAC-SHA256 channel_binding_mac

    A->>B: Dial Media over QUIC (ALPN moq-lite-07) with moq_auth_token
    Note over B: Verify moq_auth_token matches active call -> Accept MoQ Session

    par Real-Time Bidirectional Encrypted Media
        A->>B: MoQ Broadcast scytale/{call_id}/{prefix} (audio/opus-sframe + video/h264-sframe)
        B->>A: MoQ Broadcast scytale/{call_id}/{prefix} (audio/opus-sframe + video/h264-sframe)
    end

    opt Mid-Call Key Rotation
        A->>B: Encrypted CallMediaKeyRotate (new KID + secret over /scytale/ctrl/1)
        Note over A,B: Switch SFrame KID seamlessly with 3s overlap grace window
    end

    Note over A: User taps Hang Up (CVE-2026-113380 Hardened Teardown)
    Note over A: Synchronously stop Mic/Camera + flip lock-free AtomicBool terminated=true
    A--)B: Best-effort encrypted CallHangup (3s hard cutoff) + QUIC CONNECTION_CLOSE
```

### Call State Machine

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Dialing: start_call() [Outgoing]
    Idle --> Ringing: Valid CallOffer decrypted [Incoming]
    Dialing --> ConnectingMedia: Verified CallAnswer received
    Ringing --> ConnectingMedia: User accepts & CallAnswer sent
    ConnectingMedia --> Active: MoQ session + SFrame tracks established
    Dialing --> Idle: Timeout (20s) / Error / Local hangup
    Ringing --> Idle: Declined / Remote hangup
    ConnectingMedia --> Idle: Channel binding failure / Hangup
    Active --> Ending: Local or remote hangup
    Ending --> Idle: Hardware stopped & call log persisted
```

### CVE-2026-113380 Hardened Immediate Hangup
When a user hangs up:
1. Local microphone (`AudioRecord`) and camera (`CameraX` + `MediaCodec`) hardware are stopped **synchronously** on the caller's thread.
2. A lock-free Rust `AtomicBool` (`terminated`) flips to `true` **before** touching any async network queue, immediately halting SFrame encryption and MoQ publishing.
3. Only after local capture is dead does a background task send a best-effort encrypted `CallHangup` with a hard 3-second cutoff. A malicious or unresponsive peer can never keep your mic or camera active.

---

## 5. End-to-End Encrypted Chat & Attachments

Scytale's 1:1 messaging reuses the exact same `libsignal` Double Ratchet session and `/scytale/ctrl/1` Iroh QUIC control channel (up to **16 MiB** wire frames, supporting photos and documents up to **8 MB**).

```mermaid
sequenceDiagram
    participant A as Sender (Device A)
    participant DB_A as SQLCipher (Device A)
    participant B as Recipient (Device B)
    participant DB_B as SQLCipher (Device B)

    A->>DB_A: Persist ChatMessage (+ ChatAttachment blob) as Sending
    Note over A: Encrypt ChatEnvelope (text / fileName / mimeType / bytes) via libsignal
    A->>B: Reuse active call or pooled /scytale/ctrl/1 QUIC conn (or fresh 15s dial)
    Note over A: If payload is up to 48 KiB and Nostr/WS relay enabled, also publish blinded ring
    B->>B: Decrypt via libsignal Double Ratchet
    B->>DB_B: Save message & attachment blob + increment unread count
    B->>A: Send encrypted ChatEnvelope DeliveryReceipt
    A->>DB_A: Upgrade delivery state (Sending -> Sent -> Delivered)
```

---

## 6. How Iroh Relays, NAT Traversal & Hole-Punching Work

Home Wi-Fi routers and mobile carriers both place phones behind **NAT** (Network Address Translation — and on cellular, often **CGNAT / Symmetric NAT** plus **IPv6-only NAT64**). Inbound unsolicited UDP packets from the internet are normally dropped by those routers.

Here is how Scytale + Iroh `1.7.0` reliably bridge **Cellular ↔ Home Wi-Fi** without opening router ports:

```mermaid
flowchart TD
    subgraph PhoneA["Device A (Cellular 5G / CGNAT / IPv6 NAT64)"]
        JNI_A["ScytaleAndroidJni -> ConnectivityManager DNS64"]
        EP_A["Iroh Endpoint A (Ed25519 ID A)"]
        JNI_A --> EP_A
    end

    subgraph RelayBox["Iroh Relay Server (e.g. https://usw1-1.relay.n0.iroh.link)"]
        WSS["HTTPS / WebSocket Port 443 (Zero-Knowledge Packet Forwarder)"]
        QAD["QUIC Address Discovery UDP Port 7842 (Reflects Public IP:Port)"]
    end

    subgraph PhoneB["Device B (Home Wi-Fi behind Router NAT)"]
        EP_B["Iroh Endpoint B (Ed25519 ID B)"]
    end

    EP_A <-->|"1. Outbound TLS WebSocket (TCP 443)"| WSS
    EP_B <-->|"1. Outbound TLS WebSocket (TCP 443)"| WSS
    EP_A -.->|"2. QAD Probe (UDP 7842) -> Learns Public IP:Port A"| QAD
    EP_B -.->|"2. QAD Probe (UDP 7842) -> Learns Public IP:Port B"| QAD
    EP_A <==>|"3. Instant Fallback Path: Encrypted QUIC Relayed via WSS"| WSS
    WSS <==>|"3. Forwarded by EndpointId B (Relay Cannot Decrypt)"| EP_B
    EP_A <==>|"4. Simultaneous UDP Hole-Punch -> Direct P2P Upgrade (Low Latency)"| EP_B
```

### Step-by-Step Breakdown
1. **Home Relay Registration (TCP 443)**: Both phones open a persistent **outbound** HTTPS/WebSocket connection to their configured Iroh relay (for example `https://usw1-1.relay.n0.iroh.link`) and authenticate their 32-byte `EndpointId`. Because the connection is outbound port 443, home firewalls and carrier NATs allow it through.
2. **Android Cellular DNS (`ScytaleAndroidJni`)**: On startup, Scytale registers Android's `JavaVM` and `ApplicationContext` with Iroh's `n0-dns-resolver` (`install_android_jni_context`). This lets Iroh read live carrier DNS64 servers from `ConnectivityManager.getLinkProperties()` when on IPv6-only cellular networks, and automatically re-syncs whenever you switch between Wi-Fi and Cellular.
3. **Instant Connectivity via Relay**: When Device A dials Device B, Iroh immediately sends encrypted QUIC handshake packets through the shared relay so the call starts ringing right away — **even before hole-punching finishes**.
4. **QUIC Address Discovery (QAD) & Direct Hole-Punch Upgrade**:
   - Each phone probes the relay's QAD UDP port (default `7842`) to discover its external NAT-mapped `IP:port`.
   - Over the relay, both endpoints exchange encrypted Iroh DISCO hole-punching probes and send simultaneous UDP packets toward each other's public `IP:port`.
   - As soon as a direct UDP path responds, Iroh transparently migrates the live QUIC connection from **Relayed** to **Direct P2P** with zero dropped frames.
   - If a strict symmetric NAT or corporate firewall blocks direct UDP, the call continues smoothly over the encrypted relay.
5. **Zero-Restart Hot-Reload (`RelayMap::empty()`)**: Even when Scytale boots in **Zero-Server** mode, it binds Iroh with `RelayMode::Custom(RelayMap::empty())` — contacting zero external servers while keeping a dormant `RelayTransport` actor ready. Switching to any relay profile in **Network Connections** activates the relay live in under a second with zero app restart.

### What Can a Relay See?
| Visible to an Iroh Relay | Hidden from an Iroh Relay |
| :--- | :--- |
| Connecting IP addresses, timing/byte counts, and 32-byte Iroh `EndpointId`s | Call audio & video (encrypted by SFrame + QUIC TLS 1.3) |
| Which `EndpointId` is sending packets to which `EndpointId` | Chat text, photos, documents, display names, Signal keys (encrypted by `libsignal` + QUIC TLS 1.3) |

---

## 7. Complete Guide to Network Connection Options

Every option inside **Settings → Network Connections** belongs to a saved **NetworkProfile** stored in SQLCipher. You can create multiple profiles (e.g., *Home LAN*, *Public Relay*, *Self-Hosted Private*) and hot-switch between them with one tap.

```mermaid
flowchart TD
    Profile["Active NetworkProfile"] --> RelayPolicy["Iroh QUIC Relay Policy"]
    Profile --> Discovery["Peer Discovery"]
    Profile --> Signaling["Serverless Signaling / Ringing"]
    Profile --> Privacy["Privacy & Proxy Routing"]

    RelayPolicy --> R1["Disabled (Zero-Server / LAN Only)"]
    RelayPolicy --> R2["Custom Only (Your Listed Relays)"]
    RelayPolicy --> R3["Default + Custom (n0 Global + Yours)"]

    R2 --> Auth["Per-Relay Auth & QAD Port"]
    R3 --> Auth
    Auth --> A1["None (Open / Public Relay)"]
    Auth --> A2["Iroh Services API Key (Local RCAN Minting)"]
    Auth --> A3["Bearer Token (Static Secret)"]
    Auth --> A4["QAD Port (Blank=7842, 0=Off, Custom)"]

    Discovery --> D1["Local LAN mDNS (scytale-v1)"]
    Discovery --> D2["Public DNS / Pkarr (dns.iroh.link)"]
    Discovery --> D3["Custom Pkarr Publisher URL"]

    Signaling --> S1["Nostr Relay wss:// (Blinded Ephemeral Events)"]
    Signaling --> S2["Custom WebSocket wss:// (+ Custom Headers)"]
    Signaling --> S3["Direct Peer Only (None)"]

    Privacy --> P1["Force Relay Only"]
    Privacy --> P2["SOCKS5 Proxy (Tor / Orbot)"]
```

### A. Iroh QUIC Relay Policy (NAT Traversal)

| Option | How It Works | When to Use |
| :--- | :--- | :--- |
| **Disabled (Zero-Server)** | Contacts **zero** external relays. Relies solely on direct IP connectivity and local Wi-Fi mDNS. | Local Wi-Fi / LAN calling, air-gapped networks, or VPN meshes (WireGuard/Tailscale) where devices reach each other directly. |
| **Custom Only** | Connects **exclusively** to the relay URL(s) you add (e.g. `https://usw1-1.relay.n0.iroh.link`, a community Iroh Services relay, or your own self-hosted `iroh-relay`). | When you want full control over which relay handles traffic. **Important**: Both phones must either share a relay URL in their profile *or* enable **Public DNS / Pkarr Lookup** so they can find each other's home relay. |
| **Default + Custom** | Connects to Iroh's 4 built-in global public relays (`use1-1`, `usw1-1`, `euc1-1`, `aps1-1`) plus any custom relays you add, picking the lowest-latency home relay automatically. Scytale also attaches all 4 default relay URLs as rendezvous candidates when dialing. | Easiest out-of-the-box setup for calling across cellular and home Wi-Fi anywhere in the world. |

### B. Per-Relay Authentication & QAD Port Options

When adding or editing a custom Iroh relay, you can configure:

- **Auth Mode: `None`**
  - No `Authorization` header is sent. Use for open public relays (`https://usw1-1.relay.n0.iroh.link`) or unauthenticated private LAN/VPN relays.
- **Auth Mode: `Iroh Services API Key`**
  - Accepts a `services...` API key from `services.iroh.computer` (including free Community / shared relays) or an OpenSSH Ed25519 PEM private key.
  - **How it works securely**: Your API secret is **never transmitted over the network**. Scytale uses `iroh-services` locally on-device to mint a 30-day signed **RCAN (`RelayCap::Use`) capability token** cryptographically bound to *only your device's `EndpointId`*, and sends that scoped token in `Authorization: Bearer <token>`.
- **Auth Mode: `Bearer Token`**
  - Sends a static `Authorization: Bearer <token>` header (strips any leading `Bearer ` prefix automatically). Use for self-hosted `iroh-relay` deployments behind custom token auth or reverse proxies.
- **QAD Port (QUIC Address Discovery UDP Port)**
  - **Blank (Default)**: Probes UDP port `7842` for public IP discovery & direct NAT hole-punching.
  - **`0`**: Disables QAD UDP probing (pure HTTPS/WebSocket relay only — useful if UDP `7842` is blocked on restrictive networks or proxies).
  - **Custom Number (1–65535)**: Points QAD to a non-standard UDP port on a self-hosted relay.
- **Live Relay Status & Probe**
  - The **Live Relay Status** card displays real-time connection state for your home relay (`Connected`, `Connecting`, `Auth Denied: <reason>`, `Protocol Incompatible`, or error details). The **Probe** button tests reachability, RTT, and token authentication before saving.

### C. Peer Discovery Options

How does Device A know *where* Device B is right now (its current IP or Home Relay)?

| Option | How It Works | Privacy & Trade-Off |
| :--- | :--- | :--- |
| **Local LAN mDNS (`scytale-v1`)** | Broadcasts and listens on local Wi-Fi multicast DNS. Zero internet traffic. | Instant discovery on the same Wi-Fi/LAN; does not cross the public internet. |
| **Public DNS / Pkarr Lookup** | Mirrors Iroh's `N0` discovery: publishes signed Endpoint records via HTTPS `PkarrPublisher` to `dns.iroh.link` and resolves peers via `PkarrResolver` + `DnsAddressLookup`. | Allows two devices on **different** relays (e.g., US-East and EU-Central) to automatically find each other's current home relay. Shares your `EndpointId` → home relay mapping with `dns.iroh.link`. |
| **Custom Pkarr / DHT URL** | Publishes and resolves signed Pkarr records against your own HTTP Pkarr relay instead of `dns.iroh.link`. | Self-hosted global peer discovery without depending on `n0` infrastructure. |

> **How Scytale Resolves a Peer When Dialing (`resolve_peer_addr`)**:
> 1. Cached direct address hint (if present)
> 2. Any HTTP/HTTPS relay hints embedded in the contact's `ContactCard`
> 3. Enabled custom relays in your active profile (+ n0 default relays if using `Default + Custom`)
> 4. Your own currently connected home relay URL(s)
> 5. Any enabled live discovery services (mDNS, Public DNS/Pkarr, or Custom Pkarr)

### D. Serverless Signaling / Ringing Relays

Optional WebSocket relays used alongside direct QUIC dialing for best-effort signaling and small encrypted envelopes (`<= 48 KiB`):

- **Nostr Relay (`wss://...`)**:
  - Wraps each `libsignal` `WireEnvelope` inside a Nostr ephemeral event (`kind 21059`).
  - Signs **every single event** with a brand-new throwaway **ephemeral secp256k1 key** and tags it with an **hourly rotating blinded rendezvous tag** derived via `HKDF-SHA256(pair_tag_secret, floor(unix_secs / 3600))`.
  - Result: The Nostr relay cannot tell who is messaging whom or link events across hours.
- **Custom WebSocket (`wss://...`)**:
  - Connects to a custom WebSocket signaling server with optional **Custom HTTP Headers** (`Header-Name: value`, one per line — e.g., `Authorization: Bearer ...` or `X-API-Key: ...`).
- **Direct Peer Only**:
  - No external signaling relay is used; all call control and chat messages travel directly over Iroh QUIC (`/scytale/ctrl/1`).

### E. Privacy, Proxy & Background Reachability

- **Force Relay Only** (`force_relay_only`): Stored in the `NetworkProfile` and validated to require at least one enabled Iroh relay (designed for users who prefer hiding their direct IP from peers over direct hole-punch latency).
- **SOCKS5 Proxy** (`socks5_proxy`): Optional proxy URI (e.g., `socks5h://127.0.0.1:9050` for Tor/Orbot).
- **Always-Reachable Mode** (`Settings → Always-Reachable Mode`):
  - Because Scytale does **not** use Google FCM or any central push notification server, Android's Doze mode can freeze background sockets when your screen is off.
  - Enable **Always-Reachable Mode** on devices that need to receive incoming calls while backgrounded (runs a lightweight persistent Foreground Service keeping the Iroh relay socket alive).
- **Sharing Profiles (`scytale-net://` QR & JSON)**:
  - Export any `NetworkProfile` as a scannable QR code or `scytale-net://profile?v=1&d=...` URI to quickly sync network configs between your devices.
  - **Secret-Safe by Default**: Exporting strips `auth_secret` values and sensitive headers (`Authorization`, `X-API-Key`, `Cookie`, etc.) unless you explicitly toggle **"Include secrets"**.

---

## 8. Recommended Network Recipes

| Scenario | Iroh Relay Policy | Peer Discovery | Signaling Relay | Always-Reachable |
| :--- | :--- | :--- | :--- | :--- |
| **Same Wi-Fi / LAN Only (Zero Internet Servers)** | `Disabled` | `mDNS = ON`, `Public DNS = OFF` | None | Optional |
| **Cellular ↔ Home Wi-Fi (Shared Public Relay)** | `Custom Only` (`https://usw1-1.relay.n0.iroh.link`, Auth: `None`) on **both** phones | `mDNS = ON`, `Public DNS = OFF` (or `ON` for multi-relay fallback) | None | **ON** on receiving phone |
| **Global Anywhere (Auto-Select Closest Relay)** | `Default + Custom` | `mDNS = ON`, `Public DNS = ON` | Optional Nostr `wss://` | **ON** |
| **Iroh Services Community / Private Shared Relay** | `Custom Only` (`https://<region>.shared.iroh.link`, Auth: `Iroh Services API Key`) on **both** phones | `mDNS = ON`, `Public DNS = OFF` (or Custom Pkarr) | Optional | **ON** |
| **100% Self-Hosted Private Infrastructure** | `Custom Only` (`https://relay.yourdomain.com`, Auth: `Bearer Token`) | `mDNS = ON`, `Custom Pkarr URL` | Optional Custom WS `wss://` + headers | **ON** |

---

## Troubleshooting Tips (Developer Logs)

If a call or message fails to connect across networks, open **Settings → Developer → Developer Logs** and check:
1. **`iroh home relay connected: https://...`** — confirms your phone successfully authenticated and registered on its Home Relay.
2. **`iroh relay ... authentication denied: ...`** — check your relay's **Auth Mode** (`None` vs `Iroh Services API Key` vs `Bearer Token`) in **Network Connections**.
3. **`call ... dialing peer=... via relays=[...] local_relays=[...]`** — shows the exact relay URLs dialed and whether your local relay was connected. If `local_relays=[none]`, verify your active profile has an enabled relay and wait 1–2 seconds for **Live Relay Status** to show green **Connected**.
