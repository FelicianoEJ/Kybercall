# How Kybercall Works

This guide explains Kybercall's end-to-end architecture, cryptographic layers, session and call establishment, serverless group chat and async voice notes, configurable photo quality and 100 MB chunked E2EE file transfers, biometric lock and forensic self-destruct, how Iroh relays and NAT traversal work, and what every option in **Network Connections** does.

---

## Table of Contents

1. [High-Level System Architecture](#1-high-level-system-architecture)
2. [Device Identity, Encrypted Vault & Serverless Pairing](#2-device-identity-encrypted-vault--serverless-pairing)
3. [Three-Layer Encryption & Key Hierarchy](#3-three-layer-encryption--key-hierarchy)
4. [Call Establishment, Media Streaming, Screen-Awake Policy & Hardened Hangup](#4-call-establishment-media-streaming-screen-awake-policy--hardened-hangup)
5. [Serverless E2EE Chat, Group Mesh, Voice Notes & Offline Delivery Queue](#5-serverless-e2ee-chat-group-mesh-voice-notes--offline-delivery-queue)
6. [Photo Quality, EXIF Stripping, Peer Hints & Chunked E2EE File Transfer (/kybercall/file/1)](#6-photo-quality-exif-stripping-peer-hints--chunked-e2ee-file-transfer-kybercallfile1)
7. [Biometric Lock, Screen Shield, Cache Hygiene & Forensic Self-Destruct](#7-biometric-lock-screen-shield-cache-hygiene--forensic-self-destruct)
8. [How Iroh Relays, NAT Traversal & Hole-Punching Work](#8-how-iroh-relays-nat-traversal--hole-punching-work)
9. [Complete Guide to Network Connection Options](#9-complete-guide-to-network-connection-options)
10. [Recommended Network Recipes & Diagnostics](#10-recommended-network-recipes--diagnostics)

---

## 1. High-Level System Architecture

Kybercall has **no central backend, no phone-number registration, no Google FCM push server, and no hardcoded relays**. Every Android phone runs the same shared Rust cryptographic and networking engine locally inside the app process.

```mermaid
flowchart TD
    subgraph Android["Android App Layer (Kotlin + Jetpack Compose)"]
        UI["Compose Material 3 Glass UI (Home, Chat, Groups, Call, Network, Storage, Security, Guides, Logs)"]
        MediaHW["Hardware Media Pipelines (CameraX, MediaCodec H.264 + LUT, AudioRecord AEC, AAC-LC Voice Notes)"]
        MediaPolicy["Media & Photo Pipeline (ExifInterface, Lossless JpegExifStripper, MediaPolicyEvaluator)"]
        SecUX["Device Security (BiometricPrompt, FLAG_SECURE, CallWindowPolicy, Self-Destruct Shredder)"]
        Telecom["Jetpack Core-Telecom & Foreground Services (CallStyle, PARTIAL_WAKE_LOCK, Always-Reachable)"]
        Keystore["Android Keystore (StrongBox / TEE AES-256-GCM Key Wrapper)"]
        Repo["KybercallRepository (StateFlows, ConnectivityManager, Auto-Download Policy)"]
    end

    subgraph Bridge["Native Bridge (64-bit ARM64 / x86_64, 16 KB Aligned)"]
        JNI["KybercallAndroidJni (Registers JavaVM + AppContext for Android DNS64)"]
        UniFFI["UniFFI 0.33 Bindings (libkybercall_ffi.so)"]
    end

    subgraph Rust["Shared Rust Core Workspace"]
        Core["kybercall-core (Call FSM, Chat & Group Mesh, Offline Queue, /kybercall/file/1 Server/Client)"]
        Crypto["kybercall-crypto (libsignal v0.110 PQXDH, Double Ratchet, SPQR, RFC 9605 SFrame, AES-256-GCM File Cipher)"]
        Storage["kybercall-storage (Pure-Rust SQLCipher AES-256 Vault + e2ee_blobs Store)"]
        Signaling["kybercall-signaling (Iroh Endpoint, RCAN Relay Auth, Pkarr/mDNS, Nostr/WS)"]
        Media["kybercall-media (Media over QUIC moq-lite-07, Audio/Video SFrame Tracks)"]
    end

    subgraph Net["Decentralized Transport & Optional Relays"]
        QUIC["Iroh 1.7 QUIC + ML-KEM TLS 1.3 (ALPNs: /kybercall/ctrl/1, moq-lite-07, /kybercall/file/1)"]
        Relay["Optional Iroh Relays (Outbound HTTPS/WSS 443 + QAD UDP 7842)"]
        Discovery["Discovery (LAN mDNS / Pkarr HTTPS / DNS)"]
        Ring["Optional Signaling Relays (Nostr wss:// / Custom WebSocket)"]
    end

    UI --> Repo
    MediaHW <--> Repo
    MediaPolicy --> Repo
    SecUX <--> Repo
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
- **Local-First Security**: All identities, Signal sessions, chat & group history, inline attachments, offline delivery queues, file transfer keys, and network profiles live in an encrypted **SQLCipher** database (`filesDir/kybercall_vault.sqlite`) using Kybercall's pure-Rust RustCrypto AES-256-CBC/PBKDF2 provider (zero OpenSSL/Perl). Large files (`> 4 MiB`) live encrypted per chunk in `filesDir/e2ee_blobs/<transfer_id>.enc`.
- **Hardware-Backed Vault Unlock**: The 32-byte database key is wrapped inside **Android Keystore (StrongBox or TEE)**, unwrapped only while opening SQLCipher, and immediately zeroized from JVM memory.
- **Zero Build-Time Server Lock-In**: The app ships with an empty relay list (`Zero-Server (LAN & Direct)`). Every relay, API key, discovery resolver, and signaling endpoint is configured and hot-reloaded at runtime without restarting.

---

## 2. Device Identity, Encrypted Vault & Serverless Pairing

Because there is no account server or central prekey directory, peers establish cryptographic trust directly via a **ContactCard** (`kybercall://pair?v=1&d=<base64url>`).

```mermaid
flowchart LR
    subgraph Boot["1. First Launch Key Generation"]
        KS["Android Keystore (StrongBox / TEE)"] -->|"Unwraps 32B Key"| Vault["SQLCipher Vault (AES-256)"]
        Vault --> SigID["Signal IdentityKey (Curve25519) + SignedPreKey + Kyber-1024 PreKey"]
        Vault --> IrohID["Persistent Iroh Ed25519 Key (32B EndpointId)"]
    end

    subgraph Card["2. ContactCard Export (QR or Share Link)"]
        SigID --> URI["kybercall://pair?v=1&d=..."]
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
- If a contact's cryptographic `IdentityKey` ever changes unexpectedly (for example, device reinstall, Self-Destruct wipe, or an active MITM attempt), Kybercall immediately transitions that contact to `IdentityChanged`, displays a prominent warning banner, and **hard-blocks calls** until the user explicitly re-verifies Safety Numbers.

---

## 3. Three-Layer Encryption & Key Hierarchy

Every voice and video call is protected by **three independent cryptographic layers** plus **Channel Binding** tying the transport identity to the Signal identity, and large files add a dedicated **AES-256-GCM per-chunk AEAD layer**.

```mermaid
flowchart LR
    subgraph Raw["Plaintext on Device"]
        Voice["PCM16 / Opus Audio Frame"]
        Video["H.264 Video Frame (NALU)"]
        Ctrl["Call Control / Chat / Groups / Voice Notes / FileOffers"]
        BigFile["Large File (> 4 MiB, up to 100 MiB)"]
    end

    subgraph L3["Layer 3: RFC 9605 SFrame (Live Media)"]
        HKDF["HKDF-SHA512 Domain Separation (kybercall-sframe-audio-v1 / video-v1)"]
        SFrame["AES-256-GCM Per-Frame Encryption + KID + CTR Replay Window (256)"]
        Voice --> SFrame
        Video --> SFrame
        HKDF --> SFrame
    end

    subgraph FileEnc["Chunked File AEAD (256 KiB Chunks)"]
        ChunkGCM["AES-256-GCM + XOR Chunk Nonce + Bound AAD + Full SHA-256"]
        BigFile --> ChunkGCM
    end

    subgraph L2["Layer 2: signalapp/libsignal v0.110.0"]
        Signal["PQXDH (X25519 + ML-KEM/Kyber-1024) + Double Ratchet + SPQR"]
        Ctrl --> Signal
        Signal -->|"Delivers 32B Per-Direction Media Secrets & Rotates Every 60s"| HKDF
        Signal -->|"Delivers 32B file_key + 12B base_nonce + file_sha256"| ChunkGCM
    end

    subgraph L1["Layer 1: Iroh 1.7 QUIC + TLS 1.3"]
        TLS["Post-Quantum ML-KEM TLS 1.3 + Mutual Ed25519 EndpointId Auth"]
        SFrame -->|"moq-lite-07 Broadcasts"| TLS
        Signal -->|"/kybercall/ctrl/1 WireEnvelope"| TLS
        ChunkGCM -->|"/kybercall/file/1 KCFT v1 Pull"| TLS
    end

    TLS -->|"Encrypted QUIC Datagrams (Direct UDP or Zero-Knowledge Relay)"| Wire["Untrusted Network / Relay"]
```

### Why Multiple Independent Layers?
1. **Layer 1 — Transport (`iroh 1.7` QUIC + ML-KEM TLS 1.3)**: Encrypts all packet headers/streams on the wire and mutually authenticates both peers' 32-byte Ed25519 `EndpointId`s. Relays cannot read QUIC payloads.
2. **Layer 2 — Control, Messaging, Groups & Key Exchange (`signalapp/libsignal v0.110.0`)**: Provides post-quantum initial key agreement (**PQXDH**), forward secrecy and post-compromise security (**Double Ratchet** + **SPQR**), and cryptographic authentication of every call offer, answer, media key rotation, hangup, 1:1 message, pairwise group message, voice note, peer quality preference, and chunked file offer.
3. **Layer 3 — Real-Time Media Frames (RFC 9605 SFrame)**: Encrypts every individual audio and video frame with `AES_256_GCM_SHA512_128` *before* handing it to **Media over QUIC (`moq-lite-07`)**.
   - Caller and callee each generate an independent 32-byte `CallMediaSecret` (`tx_secret` / `rx_secret`), domain-separated for audio (`kybercall-sframe-audio-v1`) and video (`kybercall-sframe-video-v1`).
   - Media keys rotate seamlessly mid-call via `CallMediaKeyRotate` (incremented `KID` + 3-second dual-key overlap grace window) and enforce a 256-frame sliding replay window.
4. **Chunked Large-File AEAD (`kybercall-crypto::file_cipher`)**: Encrypts files `> 4 MiB` in 256 KiB chunks with AES-256-GCM + XOR-derived nonces + chunk/transfer-bound AAD + full-file SHA-256, keeping file keys exclusively inside Layer 2 (`libsignal`) and SQLCipher.

### QUIC ↔ Signal Channel Binding (Anti-MITM)
To guarantee that the remote Iroh transport peer is cryptographically bound to the Signal identity (preventing unknown-key-share or relay substitution attacks):
1. Caller includes a random 32-byte `offer_nonce` and `caller_iroh_endpoint_id` inside the `libsignal`-encrypted `CallOffer`.
2. Callee generates a 32-byte `answer_nonce` and computes:
   ```text
   binding_input = "kybercall-channel-bind-v1"
                   || min(ep_a, ep_b) || max(ep_a, ep_b)
                   || call_id || offer_nonce || answer_nonce
   binding_mac   = HMAC-SHA256(answer_sframe_base_key, binding_input)
   ```
3. Callee sends `binding_mac` and `answer_nonce` inside the `libsignal`-encrypted `CallAnswer`.
4. Caller verifies both the QUIC connection's authenticated `EndpointId` and `binding_mac`. Any mismatch aborts the call immediately before media starts.

---

## 4. Call Establishment, Media Streaming, Screen-Awake Policy & Hardened Hangup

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

    A->>Rel: QUIC Control Dial (ALPN /kybercall/ctrl/1, 20s timeout)
    Rel->>B: Forward encrypted QUIC packets to Device B EndpointId
    Note over A,B: Iroh concurrently attempts UDP hole-punching to upgrade to direct P2P

    A->>B: Send length-prefixed WireEnvelope (encrypted CallOffer)
    Note over B: Decrypt via libsignal, verify TrustState != IdentityChanged
    Note over B: Ring via Core-Telecom / IncomingCallActivity (FLAG_KEEP_SCREEN_ON for video)

    B->>A: User Accepts -> Send encrypted CallAnswer (rx_secret + channel_binding_mac)
    Note over A: Verify remote EndpointId + HMAC-SHA256 channel_binding_mac

    A->>B: Dial Media over QUIC (ALPN moq-lite-07) with moq_auth_token
    Note over B: Verify moq_auth_token matches active call -> Accept MoQ Session

    par Real-Time Bidirectional Encrypted Media
        A->>B: MoQ Broadcast kybercall/{call_id}/{prefix} (audio/opus-sframe + video/h264-sframe)
        B->>A: MoQ Broadcast kybercall/{call_id}/{prefix} (audio/opus-sframe + video/h264-sframe)
    end

    opt Mid-Call Video Quality Tuning & Key Rotation
        Note over A: Adjust H.264 resolution/bitrate/exposure/tint/LUT live without restarting call
        A->>B: Encrypted CallMediaKeyRotate (new KID + secret over /kybercall/ctrl/1)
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

### Video Call Screen-Awake & Lockscreen Handoff (`CallWindowPolicy`)
To prevent either the caller or callee screen from dimming and locking during long hands-free video calls (including when answering directly from the lockscreen or when watching a remote video feed with local camera muted):
- **`CallWindowPolicy.shouldKeepScreenOn`**: Returns `true` whenever a call is in `DIALING`, `RINGING`, `CONNECTING_MEDIA`, or `ACTIVE` and video is part of the call (`call.withVideo || localVideoEnabled || remoteVideoActive`). Voice-only calls return `false` so the screen sleeps naturally to save power.
- **Triple-Layer Keep-Awake**:
  1. `MainActivity` applies `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` reactively alongside synchronous + reactive `setShowWhenLocked(true)` / `setTurnScreenOn(true)` (handling incoming lockscreen handoff cleanly even before `onResume`).
  2. `ActiveCallScreen` binds `View.keepScreenOn` directly to the active Compose root view.
  3. `IncomingCallActivity` sets `FLAG_KEEP_SCREEN_ON` for incoming video calls, and `KybercallCallService` holds a ref-counted `PARTIAL_WAKE_LOCK` (`Kybercall:ActiveCallCpu`) so background CPU/QUIC transport never throttles.

### CVE-2026-113380 Hardened Immediate Hangup
When a user hangs up:
1. Local microphone (`AudioRecord`) and camera (`CameraX` + `MediaCodec`) hardware are stopped **synchronously** on the caller's thread.
2. A lock-free Rust `AtomicBool` (`terminated`) flips to `true` **before** touching any async network queue, immediately halting SFrame encryption and MoQ publishing.
3. Only after local capture is dead does a background task send a best-effort encrypted `CallHangup` with a hard 3-second cutoff. A malicious or unresponsive peer can never keep your mic or camera active.

---

## 5. Serverless E2EE Chat, Group Mesh, Voice Notes & Offline Delivery Queue

Kybercall supports 1:1 chats, **serverless E2EE group chats**, and **asynchronous AAC-LC voice notes** using the exact same `libsignal` PQXDH + Double Ratchet sessions over `/kybercall/ctrl/1` — with **zero group servers or message brokers**.

```mermaid
sequenceDiagram
    participant A as Sender (Device A)
    participant DB_A as SQLCipher (Device A)
    participant B as Member B (Online)
    participant C as Member C (Offline)

    A->>DB_A: Persist GroupMessage (+ optional voice note / attachment <= 4 MiB)
    par Pairwise libsignal Fan-Out (Zero Central Group Server)
        Note over A,B: Dial /kybercall/ctrl/1 -> Succeeds
        A->>B: libsignal ChatEnvelope (group_id, roster, text/voice_duration_ms/bytes)
        B-->>A: Encrypted DeliveryReceipt -> Mark Delivered
    and Offline Peer Handling
        Note over A,C: Dial /kybercall/ctrl/1 -> Peer Offline (Aborts BEFORE Ratchet Advance)
        A->>DB_A: Enqueue (target_peer=C, message_id, group_id) in pending_deliveries
    end

    Note over C: Later: Device C comes online (connects to relay or dials A)
    C->>A: Authenticated QUIC connection / Relay Reconnect / Network Change
    A->>DB_A: Auto-Flush pending_deliveries for Peer C
    A->>C: Encrypt & Deliver queued ChatEnvelope (auto-materializes group from roster)
    C-->>A: Encrypted DeliveryReceipt -> Remove from pending_deliveries
```

### How Each Capability Works
- **Serverless Pairwise Group Mesh**: Creating a group generates a UUID `group_id` locally and sends a control `ChatEnvelope` (`is_group_control=true, action="sync"`) to every member individually over their own 1:1 Signal session. Every content message also carries `group_id`, `group_name`, and `group_member_peer_ids` so a peer who was offline at creation time automatically reconstructs the group upon receiving the first message.
- **Asynchronous Voice Notes**: Android `MediaRecorder` records mono **24 kHz / 32 kbps AAC-LC** (`.m4a`, `audio/mp4`, up to 180 seconds / ~720 KB), renders a live amplitude waveform in the composer, sends it encrypted inside `ChatEnvelope` with `voice_duration_ms`, persists it inside SQLCipher (`chat_attachments` / `group_attachments`), and shreds the temporary recording file immediately.
- **Durable Offline Delivery Queue (`pending_deliveries`)**: When a recipient is unreachable and no external Nostr/WS relay is configured, `deliver_control_envelope_to_peer` attempts the QUIC dial *before* advancing the Double Ratchet so no ratchet keys are wasted on failed dials. Queued messages, voice notes, and file offers auto-flush whenever:
  1. That peer opens an authenticated incoming QUIC connection (matching its Ed25519 `EndpointId`),
  2. The local device's Iroh home relay reconnects,
  3. Android `ConnectivityManager` reports a network switch (Wi-Fi ↔ Cellular), or
  4. The user resumes Kybercall into the foreground.

---

## 6. Photo Quality, EXIF Stripping, Peer Hints & Chunked E2EE File Transfer (`/kybercall/file/1`)

Kybercall gives both senders and receivers complete control over **compression vs. uncompressed originals**, **metadata privacy**, and **large file transfers up to 100 MB** without requiring devices to lock into one rigid global setting.

### A. Configurable Photo Quality, EXIF Pipeline & Advisory Peer Hints

```mermaid
flowchart TD
    Pick["User Picks Photo in Chat / Group"] --> HintCheck{"1:1 Chat & Respect Peer Hint ON?"}
    HintCheck -->|"Yes (Peer advertises Standard / HD / Original)"| AutoPick["Auto-select Peer's Preferred Tier + Show Banner"]
    HintCheck -->|"No / Group / Peer = Any"| LocalDef["Use Local Default (Standard / HD / Original)"]
    AutoPick --> PreviewBar["Staged Preview Bar (1-Tap Override Chips: Standard / HD / Original)"]
    LocalDef --> PreviewBar

    PreviewBar -->|"Standard (1600px, 85%) or HD (2560px, 92%)"| Resize["Decode + Apply ExifInterface Rotation + Re-encode JPEG (EXIF Stripped)"]
    PreviewBar -->|"Original (Uncompressed)"| StripCheck{"Strip EXIF Metadata ON & JPEG?"}
    StripCheck -->|"Yes"| Lossless["JpegExifStripper: Lossless APP1/APP13/COM Removal (Preserves Pixels + ICC APP2)"]
    StripCheck -->|"No / Non-JPEG (PNG, HEIC, WebP)"| RawCopy["Stream Exact Native Bytes Unmodified"]

    Resize --> SizeCheck{"Prepared File Size <= 4 MiB?"}
    Lossless --> SizeCheck
    RawCopy --> SizeCheck

    SizeCheck -->|"Yes (<= 4 MiB)"| Inline["Inline Signal ChatEnvelope + SQLCipher Blob (Max Wire 32 MiB)"]
    SizeCheck -->|"No (4 MiB .. 100 MiB)"| Chunked["256 KiB AES-256-GCM Chunked Blob -> e2ee_blobs/ + /kybercall/file/1 Offer"]
```

- **Three Quality Tiers**:
  - **Standard (Default)**: Resized to max `1600 px` long edge, `85%` JPEG, EXIF orientation baked in & metadata stripped (~150–400 KB).
  - **HD**: Resized to max `2560 px` long edge, `92%` JPEG, EXIF orientation baked in & metadata stripped (~600 KB–2 MB).
  - **Original (Uncompressed)**: Zero resizing and zero pixel recompression (full native resolution & format up to `100 MiB`). When **Strip EXIF Metadata** is enabled on a JPEG, `JpegExifStripper` strips `APP1` (EXIF/GPS/XMP), `APP13` (IPTC), and `COM` segments directly at the container level without touching DCT pixel blocks, keeping `APP0` (JFIF) and `APP2` (ICC color profiles) intact.
- **Advisory Peer Quality Hints (Option 3)**:
  - Each device selects an **Incoming Photo Preference** (`No Preference`, `Prefer Standard`, `Prefer HD`, or `Prefer Original`) in **Settings → Storage, Files & Media Quality**.
  - Changes broadcast immediately to online paired contacts via `ControlMessage::PeerMediaPreference` (tag 17) and are also piggybacked on every outgoing `ChatEnvelope` (`sender_preferred_photo_quality`, tag 22) so offline peers converge automatically on the next message.
  - Senders with **Respect Peer Quality Hints** enabled automatically stage photos at the peer's preferred tier, while keeping full override control via the 1-tap `Standard` / `HD` / `Original` chips in the preview bar.

### B. Resumable Chunked E2EE File Transfer (`/kybercall/file/1`) & Receiver Auto-Download Policy

```mermaid
sequenceDiagram
    autonumber
    participant A as Sender (Device A)
    participant BlobA as filesDir/e2ee_blobs/ (A)
    participant B as Receiver (Device B)
    participant BlobB as filesDir/e2ee_blobs/ (B)

    Note over A: File > 4 MiB (up to 100 MiB)
    A->>BlobA: Stream 256 KiB chunks -> AES-256-GCM (XOR nonce + bound AAD) + SHA-256
    Note over A: Save transfer key/nonce/SHA-256 in SQLCipher file_transfers & shred staging file
    A->>B: Signal ChatEnvelope FileOffer (/kybercall/ctrl/1: transfer_id, file_key, nonce, sha256, <=32KB preview_jpeg)

    Note over B: Persist offer in SQLCipher & render ChunkedFileOfferCard with preview thumbnail
    Note over B: Evaluate MediaPolicyEvaluator (Wi-Fi limit vs Cellular limit, 0 = Always ask)

    alt Under Auto-Download Limit OR User Taps Download
        B->>A: Dial Iroh QUIC ALPN /kybercall/file/1
        B->>A: KCFT v1 Pull Request (transfer_id, start_chunk=received_chunks, HMAC-SHA256(file_key, ...))
        Note over A: Verify constant-time HMAC + QUIC EndpointId is paired recipient / group member
        A->>BlobA: O(1) Seek to start_chunk * (chunk_size + 16)
        loop Streaming Verified Chunks (O(1) RAM)
            A->>B: [4B cipher_len][AES-256-GCM chunk ciphertext]
            B->>B: Verify AES-256-GCM tag + AAD (transfer_id, chunk_idx, total_chunks)
            B->>BlobB: Append encrypted chunk + persist received_chunks progress
        end
        Note over B: Verify whole-file SHA-256 == file_sha256 -> Mark status = completed
    end

    opt User Taps Open or Save to Gallery / Downloads
        B->>BlobB: Streaming decrypt_message_attachment_to_file (Zero-OOM)
        Note over B: Share via FileProvider (cache/attachments/) OR write to MediaStore Pictures/Kybercall / Downloads/Kybercall
    end
```

### Where Files Live on Disk
| Storage Location | Encrypted? | Visible in Android Gallery? | Lifecycle & Cleanup |
| :--- | :--- | :--- | :--- |
| `filesDir/kybercall_vault.sqlite` | **Yes** (SQLCipher AES-256, StrongBox/TEE KEK) | No (app-private) | Stores messages, voice notes, inline attachments (`≤ 4 MiB`), and chunk transfer keys |
| `filesDir/e2ee_blobs/<id>.enc` | **Yes** (per-chunk AES-256-GCM) | No (app-private) | Stores encrypted chunks for files `> 4 MiB` up to `100 MiB` |
| `cacheDir/attachments/` & `cacheDir/staging/` | Temporary plaintext only while staging or handing to external viewer | No (private cache) | Staging files shredded immediately after encrypt/save; export cache **auto-shredded on vault lock/background** (and via **Shred Export Cache Now**) |
| `Pictures/Kybercall/` & `Downloads/Kybercall/` | Plaintext (user-requested export) | **Yes** (Android MediaStore) | Created **only** when the user explicitly taps **Save to Gallery / Downloads** |

---

## 7. Biometric Lock, Screen Shield, Cache Hygiene & Forensic Self-Destruct

```mermaid
flowchart TD
    Trigger["Lock / Wipe Trigger"] --> LockPath["Biometric / PIN Lock"]
    Trigger --> WipePath["Self-Destruct Wipe"]

    LockPath --> L1["Cold Start / Background > Auto-Lock Timer (0s..15m)"]
    L1 --> L2["Apply FLAG_SECURE + Overlay BiometricLockOverlay + Auto-Shred Export Cache"]
    L2 --> L3["AndroidX BiometricPrompt (BIOMETRIC_STRONG or DEVICE_CREDENTIAL)"]
    L3 -->|"Success"| Unlock["Reset Failed Counter & Resume App"]
    L3 -->|"Failed >= Max Attempts (Optional)"| WipePath

    WipePath --> W1["Manual WIPE / Failed-Unlock Limit / Dead-Man Inactivity Timer (7..30d)"]
    W1 --> W2["1. Synchronously Stop Calls, Mic/Camera, Voice Recorder & Foreground Services"]
    W2 --> W3["2. Cancel All Notifications & Await KybercallEngine.shutdown()"]
    W3 --> W4["3. 2-Pass Forensic Shred (SecureRandom + Zero + fsync) on Vault, e2ee_blobs, Caches, Logs & Wallpapers"]
    W4 --> W5["4. Cryptographic Erasure: Delete Android Keystore KEK (net.felicianoej.kybercall.vault.kek.v1) + Clear Prefs/DataStore"]
    W5 --> W6["5. Re-Bootstrap Fresh Blank Identity"]
```

- **Why Both 2-Pass Shredding AND Keystore Deletion?** On flash storage (UFS/eMMC), controller wear-leveling can retain physical copies of overwritten blocks. Destroying the non-exportable hardware **Android Keystore KEK** (`net.felicianoej.kybercall.vault.kek.v1`) provides **cryptographic erasure**, rendering any uncollected encrypted SQLCipher or `e2ee_blobs` pages permanently unreadable.
- **Screen Shield (`FLAG_SECURE`)**: Independently toggleable in **Settings → Security & Self-Destruct** (and always enforced while the vault is locked) to prevent screenshots, screen recordings, and Android Recents thumbnails from capturing chat or call screens.

---

## 8. How Iroh Relays, NAT Traversal & Hole-Punching Work

Home Wi-Fi routers and mobile carriers both place phones behind **NAT** (Network Address Translation — and on cellular, often **CGNAT / Symmetric NAT** plus **IPv6-only NAT64**). Inbound unsolicited UDP packets from the internet are normally dropped by those routers.

Here is how Kybercall + Iroh `1.7.0` reliably bridge **Cellular ↔ Home Wi-Fi** without opening router ports:

```mermaid
flowchart TD
    subgraph PhoneA["Device A (Cellular 5G / CGNAT / IPv6 NAT64)"]
        JNI_A["KybercallAndroidJni -> ConnectivityManager DNS64"]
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
2. **Android Cellular DNS (`KybercallAndroidJni`)**: On startup, Kybercall registers Android's `JavaVM` and `ApplicationContext` with Iroh's `n0-dns-resolver` (`install_android_jni_context`). This lets Iroh read live carrier DNS64 servers from `ConnectivityManager.getLinkProperties()` when on IPv6-only cellular networks, and automatically re-syncs whenever you switch between Wi-Fi and Cellular.
3. **Instant Connectivity via Relay**: When Device A dials Device B, Iroh immediately sends encrypted QUIC handshake packets through the shared relay so calls, chats, and `/kybercall/file/1` streams start right away — **even before hole-punching finishes**.
4. **QUIC Address Discovery (QAD) & Direct Hole-Punch Upgrade**:
   - Each phone probes the relay's QAD UDP port (default `7842`) to discover its external NAT-mapped `IP:port`.
   - Over the relay, both endpoints exchange encrypted Iroh DISCO hole-punching probes and send simultaneous UDP packets toward each other's public `IP:port`.
   - As soon as a direct UDP path responds, Iroh transparently migrates the live QUIC connection from **Relayed** to **Direct P2P** with zero dropped frames.
   - If a strict symmetric NAT or corporate firewall blocks direct UDP, traffic continues smoothly over the encrypted relay.
5. **Zero-Restart Hot-Reload (`RelayMap::empty()`)**: Even when Kybercall boots in **Zero-Server** mode, it binds Iroh with `RelayMode::Custom(RelayMap::empty())` — contacting zero external servers while keeping a dormant `RelayTransport` actor ready. Switching to any relay profile in **Network Connections** activates the relay live in under a second with zero app restart.

### What Can a Relay See?
| Visible to an Iroh Relay | Hidden from an Iroh Relay |
| :--- | :--- |
| Connecting IP addresses, timing/byte counts, and 32-byte Iroh `EndpointId`s | Call audio & video (encrypted by SFrame + QUIC TLS 1.3) |
| Which `EndpointId` is sending packets to which `EndpointId` | Chat text, group rosters, voice notes, photos, chunked files, display names, Signal keys (encrypted by `libsignal` + AES-256-GCM + QUIC TLS 1.3) |

---

## 9. Complete Guide to Network Connection Options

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

    Discovery --> D1["Local LAN mDNS (kybercall-v1)"]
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
| **Default + Custom** | Connects to Iroh's 4 built-in global public relays (`use1-1`, `usw1-1`, `euc1-1`, `aps1-1`) plus any custom relays you add, picking the lowest-latency home relay automatically. Kybercall also attaches all 4 default relay URLs as rendezvous candidates when dialing. | Easiest out-of-the-box setup for calling across cellular and home Wi-Fi anywhere in the world. |

### B. Per-Relay Authentication & QAD Port Options

When adding or editing a custom Iroh relay, you can configure:

- **Auth Mode: `None`**: No `Authorization` header is sent. Use for open public relays (`https://usw1-1.relay.n0.iroh.link`) or unauthenticated private LAN/VPN relays.
- **Auth Mode: `Iroh Services API Key`**: Accepts a `services...` API key from `services.iroh.computer` (including free Community / shared relays) or an OpenSSH Ed25519 PEM private key. Your API secret is **never transmitted over the network** — `iroh-services` mints a 30-day signed **RCAN (`RelayCap::Use`) capability token** locally on-device cryptographically bound to *only your device's `EndpointId`*.
- **Auth Mode: `Bearer Token`**: Sends a static `Authorization: Bearer <token>` header (strips any leading `Bearer ` prefix automatically). Use for self-hosted `iroh-relay` deployments behind custom token auth or reverse proxies.
- **QAD Port (QUIC Address Discovery UDP Port)**: Blank = default UDP `7842`; `0` = disables QAD UDP probing (pure HTTPS/WebSocket relay only); custom 1–65535 = custom UDP port on a self-hosted relay.
- **Live Relay Status & Probe**: Displays real-time connection state for your home relay (`Connected`, `Connecting`, `Auth Denied: <reason>`, `Protocol Incompatible`, or error details). The **Probe** button tests reachability, RTT, and token authentication before saving.

### C. Peer Discovery Options

| Option | How It Works | Privacy & Trade-Off |
| :--- | :--- | :--- |
| **Local LAN mDNS (`kybercall-v1`)** | Broadcasts and listens on local Wi-Fi multicast DNS. Zero internet traffic. | Instant discovery on the same Wi-Fi/LAN; does not cross the public internet. |
| **Public DNS / Pkarr Lookup** | Mirrors Iroh's `N0` discovery: publishes signed Endpoint records via HTTPS `PkarrPublisher` to `dns.iroh.link` and resolves peers via `PkarrResolver` + `DnsAddressLookup`. | Allows two devices on **different** relays (e.g., US-East and EU-Central) to automatically find each other's current home relay. Shares your `EndpointId` → home relay mapping with `dns.iroh.link`. |
| **Custom Pkarr / DHT URL** | Publishes and resolves signed Pkarr records against your own HTTP Pkarr relay instead of `dns.iroh.link`. | Self-hosted global peer discovery without depending on `n0` infrastructure. |

> **How Kybercall Resolves a Peer When Dialing (`resolve_peer_addr`)**:
> 1. Cached direct address hint (if present)
> 2. Any HTTP/HTTPS relay hints embedded in the contact's `ContactCard`
> 3. Enabled custom relays in your active profile (+ n0 default relays if using `Default + Custom`)
> 4. Your own currently connected home relay URL(s)
> 5. Any enabled live discovery services (mDNS, Public DNS/Pkarr, or Custom Pkarr)

### D. Serverless Signaling / Ringing Relays

Optional WebSocket relays used alongside direct QUIC dialing for best-effort signaling and small encrypted envelopes (`<= 48 KiB`):
- **Nostr Relay (`wss://...`)**: Wraps each `libsignal` `WireEnvelope` inside a Nostr ephemeral event (`kind 21059`), signed with a single-use **ephemeral secp256k1 key** and addressed to an **hourly rotating blinded rendezvous tag** `HKDF-SHA256(pair_tag_secret, floor(unix_secs / 3600))`.
- **Custom WebSocket (`wss://...`)**: Connects to a custom WebSocket signaling server with optional **Custom HTTP Headers** (`Header-Name: value`, one per line).
- **Direct Peer Only**: No external signaling relay is used; all call control, chats, groups, and file offers travel directly over Iroh QUIC (`/kybercall/ctrl/1`).

### E. Privacy, Proxy, Background Reachability & Profile Sharing

- **Force Relay Only** (`force_relay_only`): Stored in the `NetworkProfile` and validated to require at least one enabled Iroh relay (trades direct hole-punch latency for hiding your public IP from peers).
- **SOCKS5 Proxy** (`socks5_proxy`): Optional proxy URI (e.g., `socks5h://127.0.0.1:9050` for Tor/Orbot).
- **Always-Reachable Mode** (`Settings → Always-Reachable Mode`): Runs a lightweight persistent Foreground Service keeping the Iroh relay socket alive so calls, messages, voice notes, and group notifications arrive reliably even while Kybercall is backgrounded or the screen is locked — with zero Google FCM push servers.
- **Sharing Profiles (`kybercall-net://` QR & JSON)**: Export any `NetworkProfile` as a scannable QR code or `kybercall-net://profile?v=1&d=...` URI. **Secret-Safe by Default**: strips `auth_secret` values and sensitive headers (`Authorization`, `X-API-Key`, `Cookie`, etc.) unless you explicitly toggle **"Include secrets"**.

---

## 10. Recommended Network Recipes & Diagnostics

| Scenario | Iroh Relay Policy | Peer Discovery | Signaling Relay | Always-Reachable |
| :--- | :--- | :--- | :--- | :--- |
| **Same Wi-Fi / LAN Only (Zero Internet Servers)** | `Disabled` | `mDNS = ON`, `Public DNS = OFF` | None | Optional |
| **Cellular ↔ Home Wi-Fi (Shared Public Relay)** | `Custom Only` (`https://usw1-1.relay.n0.iroh.link`, Auth: `None`) on **both** phones | `mDNS = ON`, `Public DNS = OFF` (or `ON` for multi-relay fallback) | None | **ON** on receiving phone |
| **Global Anywhere (Auto-Select Closest Relay)** | `Default + Custom` | `mDNS = ON`, `Public DNS = ON` | Optional Nostr `wss://` | **ON** |
| **Iroh Services Community / Private Shared Relay** | `Custom Only` (`https://<region>.shared.iroh.link`, Auth: `Iroh Services API Key`) on **both** phones | `mDNS = ON`, `Public DNS = OFF` (or Custom Pkarr) | Optional | **ON** |
| **100% Self-Hosted Private Infrastructure** | `Custom Only` (`https://relay.yourdomain.com`, Auth: `Bearer Token`) | `mDNS = ON`, `Custom Pkarr URL` | Optional Custom WS `wss://` + headers | **ON** |

### Troubleshooting Tips (Developer Logs & In-App Guides)

Open **Settings → How-To Guides** for both plain-English walkthroughs and technical references, or **Settings → Developer → Developer Logs** to inspect live `[Rust]` + `[Android]` diagnostics:
1. **`iroh home relay connected: https://...`** — confirms your phone successfully authenticated and registered on its Home Relay.
2. **`iroh relay ... authentication denied: ...`** — check your relay's **Auth Mode** (`None` vs `Iroh Services API Key` vs `Bearer Token`) in **Network Connections**.
3. **`call ... dialing peer=... via relays=[...] local_relays=[...]`** — shows exact relay URLs dialed and whether your local relay was connected.
4. **`flushing N queued offline item(s)`** — confirms asynchronous offline messages, group items, or voice notes are draining automatically on reconnect.
5. **`file pull authenticated transfer=...`** — confirms chunked E2EE `/kybercall/file/1` transfer is streaming and verifying per-chunk AES-256-GCM tags.
6. **`H.264 decoder started: c2.*`** — verifies hardware `MediaCodec` pipeline initialization; run **H.264 Loopback Diagnostic** in Settings to benchmark local encoder/decoder performance.
