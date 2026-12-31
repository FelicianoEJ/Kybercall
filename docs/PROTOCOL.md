# Kybercall Cryptographic & Wire Protocol Specification

## 1. Cryptographic Layers (Defense in Depth)

Kybercall enforces **three independent layers** of end-to-end protection for 1:1 voice and video calls, plus dedicated chunked AEAD encryption for large files:

1. **Layer 1 — Transport (Iroh QUIC + Post-Quantum ML-KEM TLS 1.3)**:
   - Every device holds a persistent Ed25519 Iroh endpoint key (`EndpointId`).
   - Direct P2P UDP hole-punching is preferred; optional user-configured Iroh relays provide encrypted QUIC fallback when blocked by symmetric NAT or CGNAT.
2. **Layer 2 — Control, Identity, Chat, Groups & Key Agreement (`signalapp/libsignal` v0.110.0)**:
   - All call setup (`CallOffer`, `CallAnswer`), key rotation (`CallMediaKeyRotate`), state toggles, hangup messages, 1:1 chats, pairwise group fan-out messages, voice notes, chunked file offers, and peer quality preferences (`PeerMediaPreference`) are encrypted via `libsignal-protocol` (**PQXDH** X25519 + ML-KEM/Kyber1024 + **Double Ratchet** + **SPQR**).
   - Identities are verified out-of-band via official Signal **Safety Numbers** (`libsignal_protocol::Fingerprint` — 60-digit numeric + scannable QR). Any unexpected remote `IdentityKey` change raises `UntrustedIdentity` and blocks calls until explicitly re-verified.
3. **Layer 3 — Real-Time Media Frames (RFC 9605 SFrame)**:
   - Real-time Opus/WB-PCM audio and Annex-B H.264 video frames are encrypted *before* Media over QUIC (`iroh-live` / `moq-lite-07`) transport using **RFC 9605 SFrame** (`AES_256_GCM_SHA512_128`).
   - Fresh 32-byte per-direction media secrets are generated per call, delivered strictly inside Layer 2 (`libsignal` Double Ratchet), domain-separated via HKDF-SHA512 (`kybercall-sframe-audio-v1` / `kybercall-sframe-video-v1`), and rotated every 60 seconds with a 3-second overlap grace window.
4. **Chunked Large-File AEAD (`kybercall-crypto::file_cipher`)**:
   - Files larger than **4 MiB** (up to **100 MiB**) are encrypted locally in **256 KiB** plaintext chunks with **AES-256-GCM** using a random 32-byte `file_key` and 12-byte `base_nonce`, delivered strictly inside a Layer 2 Signal `ChatEnvelope` FileOffer and pulled directly over ALPN `/kybercall/file/1`.

## 2. Channel Binding (Binding Iroh QUIC to Signal Identity)

To prevent relay or unknown-key-share substitution between the Iroh transport and the Signal Protocol session:

- Both peers derive a QUIC connection binding transcript from the mutually authenticated Iroh endpoints, call ID, and 32-byte offer/answer nonces:
  `binding_input = "kybercall-channel-bind-v1" || min(ep_a, ep_b) || max(ep_a, ep_b) || call_id || offer_nonce || answer_nonce`
- Inside `CallAnswer` (which is encrypted & authenticated by `libsignal` Double Ratchet), the callee includes `binding_mac = HMAC-SHA256(answer_sframe_base_key, binding_input)` alongside the verified `EndpointId`.
- The caller rejects the call immediately if the remote Iroh peer's `EndpointId` does not match the paired contact or if `binding_mac` verification fails.

## 3. Serverless Pairing, PreKey Distribution & Network Profiles

- **ContactCard (`kybercall://pair?v=1&d=<base64url>`)**:
  - Carries Signal `IdentityKey` (33B), `DeviceId`, `RegistrationId`, EC `SignedPreKey` + signature, ML-KEM/Kyber1024 last-resort `PreKey` + signature (full offline mode) or SHA-256 bundle digest (compact QR mode), Iroh `EndpointId` (32B), `pair_tag_secret`, and optional peer relay hints.
- **Zero Build-Time Server Lock-In**:
  - All Iroh relays (with `None`, `IrohServicesApiKey` local RCAN minting, or `BearerToken` auth + optional QAD UDP port), Pkarr/DHT publishers, Nostr (`wss://`) ringing relays, and generic WebSocket relays (with custom HTTP headers) are stored in SQLCipher `network_profiles` and hot-reloaded at runtime via `KybercallEngine::save_and_apply_network_profile`.
  - When Nostr ringing relays are configured by the user, `libsignal` ciphertexts are wrapped inside fresh **ephemeral secp256k1** events addressed to a rotating hourly blinded tag `HKDF-SHA256(pair_tag_secret, floor(unix_secs / 3600))` so relays cannot observe persistent sender/recipient graphs.

## 4. Wire Framing & ALPN Multiplexing

Kybercall's single Iroh QUIC endpoint multiplexes three dedicated ALPN protocols:

### A. Iroh Control & Messaging Stream (`ALPN: /kybercall/ctrl/1`)
- Big-endian `u32` length prefix (max **`MAX_WIRE_FRAME_BYTES = 32 MiB`**, supporting inline encrypted attachments up to **`MAX_CHAT_ATTACHMENT_BYTES = 24 MiB`**, with attachments **`≤ 4 MiB`** sent inline by default) followed by serialized `WireEnvelope` Protobuf containing sender `IdentityKey`, `SignalCiphertextType` (`PreKey` | `Whisper`), and opaque `libsignal` ciphertext bytes.
- Decrypted plaintext is a `ControlMessage` Protobuf (`CallOffer`, `CallAnswer`, `CallMediaKeyRotate`, `CallStateUpdate`, `CallHangup`, `PreKeyReplenish`, `ChatEnvelope`, or `PeerMediaPreference` [tag 17]).
- **`ChatEnvelope` extensions**:
  - **Voice notes**: `voice_duration_ms` (tag 10) for mono 24 kHz / 32 kbps AAC-LC `.m4a` (`audio/mp4`, up to 180s).
  - **Serverless group mesh**: `group_id` (11), `group_name` (12), `group_member_peer_ids` (13), `is_group_control` (14), `group_control_action` (15) fanned out pairwise over each member's Signal session with resilient roster self-healing and SQLCipher `pending_deliveries` offline queuing (dial happens *before* Double Ratchet advance when no external relay is configured).
  - **Chunked FileOffer metadata**: `file_transfer_id` (16), `file_key` (17, 32B), `file_nonce` (18, 12B), `file_sha256` (19, 32B), `file_chunk_size` (20, default 256 KiB), `file_preview_jpeg` (21, ≤ 32 KiB inline thumbnail).
  - **Advisory media quality hint**: `sender_preferred_photo_quality` (22; `0=NoPreference`, `1=PreferStandard`, `2=PreferHigh`, `3=PreferOriginal`) piggybacked on outgoing messages alongside explicit `PeerMediaPreference` broadcasts.

### B. Chunked E2EE File Transfer Stream (`ALPN: /kybercall/file/1`)
- Used when an attachment exceeds `INLINE_ATTACHMENT_THRESHOLD_BYTES` (`4 MiB`), up to `MAX_CHUNKED_FILE_BYTES` (`100 MiB`).
- **Chunk Encryption (`kybercall-crypto/src/file_cipher.rs`)**:
  - `chunk_nonce[0..4] = base_nonce[0..4]`, `chunk_nonce[4..12] = base_nonce[4..12] XOR chunk_index.to_be_bytes()`.
  - `AAD = "kybercall-file-chunk-v1:" || transfer_id || ":" || chunk_index || ":" || total_chunks`.
  - Ciphertext format on disk (`filesDir/e2ee_blobs/<transfer_id>.enc`): fixed-stride encrypted chunks (`chunk_size + 16B GCM tag` for every non-final chunk), enabling O(1) seek resume on the sender.
- **Pull Request Frame (`KCFT` v1 — Receiver → Sender)**:
  - `[4B "KCFT"][1B version=1][1B transfer_id_len][transfer_id UTF-8][4B start_chunk_be32][32B request_mac]`
  - `request_mac = HMAC-SHA256(file_key, "kybercall-file-pull-v1:" || transfer_id || start_chunk_be32)`.
  - Sender verifies both `request_mac` (constant-time) and that the QUIC peer's authenticated `EndpointId` belongs to the authorized recipient or group roster before streaming.
- **Pull Response Stream (Sender → Receiver)**:
  - `[1B status (0=OK, 1=NotFound, 2=Unauthorized, 3=Invalid)][8B total_plain_bytes_be64][4B chunk_size_be32][4B total_chunks_be32]`
  - Followed for each chunk `i` in `start_chunk..total_chunks` by `[4B cipher_len_be32][cipher_bytes]`.
- Receiver authenticates every chunk's AES-256-GCM tag + AAD as it streams to disk (keeping RAM usage O(1) per chunk), resumes cleanly from `received_chunks` on disconnect, and verifies the whole-file **SHA-256** digest against `file_sha256` before marking the transfer `completed`.

### C. MoQ Media Broadcasts (`ALPN: moq-lite-07` via `iroh-live`)
- Broadcast path: `kybercall/<call_id>/<sender_ep_prefix>`
- Separate tracks: `audio/opus-sframe` and `video/h264-sframe`
- Every MoQ object payload is a self-framing RFC 9605 SFrame packet `[SFrame Header (KID, CTR)][AES-256-GCM Ciphertext][16B Auth Tag]`.
- Unauthenticated or replayed frames are dropped prior to decoding.
