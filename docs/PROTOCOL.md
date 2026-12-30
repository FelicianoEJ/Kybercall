# Scytale Cryptographic & Wire Protocol Specification (v1)

## 1. Cryptographic Layers (Defense in Depth)

Scytale enforces **three independent layers** of end-to-end protection for 1:1 voice and video calls:

1. **Layer 1 — Transport (Iroh QUIC + TLS 1.3)**:
   - Every device holds a persistent Ed25519 Iroh endpoint key (`EndpointId`).
   - Direct P2P UDP hole-punching is preferred; optional user-configured Iroh relays provide encrypted QUIC fallback when blocked by symmetric NAT.
2. **Layer 2 — Control, Identity & Key Agreement (`signalapp/libsignal`)**:
   - All call setup (`CallOffer`, `CallAnswer`), key rotation (`CallMediaKeyRotate`), state toggles, and hangup messages are encrypted via `libsignal-protocol` (**PQXDH** X25519 + ML-KEM/Kyber1024 + **Double Ratchet** + **SPQR**).
   - Identities are verified out-of-band via official Signal **Safety Numbers** (`libsignal_protocol::Fingerprint` — 60-digit numeric + scannable QR). Any unexpected remote `IdentityKey` change raises `UntrustedIdentity` and blocks calls until explicitly re-verified.
3. **Layer 3 — Real-Time Media Frames (RFC 9605 SFrame)**:
   - Real-time Opus audio and H.264 video frames are encrypted *before* Media over QUIC (`iroh-live` / `moq-lite-07`) transport using **RFC 9605 SFrame** (`AES_256_GCM_SHA512_128`).
   - Fresh 32-byte per-direction media secrets are generated per call, delivered strictly inside Layer 2 (`libsignal` Double Ratchet), domain-separated via HKDF-SHA512 (`scytale-sframe-audio-v1` / `scytale-sframe-video-v1`), and rotated every 60 seconds with a 3-second overlap grace window.

## 2. Channel Binding (Binding Iroh QUIC to Signal Identity)

To prevent relay or unknown-key-share substitution between the Iroh transport and the Signal Protocol session:

- Both peers derive a 32-byte QUIC connection binding token from the mutually authenticated Iroh endpoints and call ID:
  `binding_input = "scytale-channel-bind-v1" || min(ep_a, ep_b) || max(ep_a, ep_b) || call_id || offer_nonce || answer_nonce`
- Inside `CallAnswer` (which is encrypted & authenticated by `libsignal` Double Ratchet), the callee includes `binding_mac = HMAC-SHA256(answer_sframe_base_key, binding_input)` alongside the verified `EndpointId`.
- The caller rejects the call immediately if the remote Iroh peer's `EndpointId` does not match the paired contact or if `binding_mac` verification fails.

## 3. Serverless Pairing & PreKey Distribution

- **ContactCard (`scytale://pair?v=1&d=<base64url>`)**:
  - Carries Signal `IdentityKey` (33B), `DeviceId`, `RegistrationId`, EC `SignedPreKey` + signature, ML-KEM/Kyber1024 last-resort `PreKey` + signature (full offline mode) or SHA-256 bundle digest (compact QR mode), Iroh `EndpointId` (32B), and optional peer relay hints.
- **Zero Build-Time Server Lock-In**:
  - All Iroh relays, Pkarr/DHT publishers, Nostr (`wss://`) ringing relays, and generic WebSocket relays are stored in SQLCipher `network_profiles` and hot-reloaded at runtime via `ScytaleEngine::save_and_apply_network_profile`.
  - When Nostr ringing relays are configured by the user, `libsignal` ciphertexts are wrapped inside fresh **ephemeral secp256k1** events addressed to a rotating hourly blinded tag `HKDF-SHA256(pair_tag_secret, floor(unix_secs / 3600))` so relays cannot observe persistent sender/recipient graphs.

## 4. Wire Framing

### Iroh Control Stream (`ALPN: /scytale/ctrl/1`)
- Big-endian `u32` length prefix (max 16 MiB, supporting encrypted photos and documents up to 8 MB) followed by serialized `WireEnvelope` Protobuf containing sender `IdentityKey`, `SignalCiphertextType` (`PreKey` | `Whisper`), and opaque `libsignal` ciphertext bytes.
- Decrypted plaintext is a `ControlMessage` Protobuf (`CallOffer`, `CallAnswer`, `CallMediaKeyRotate`, `CallStateUpdate`, `CallHangup`, `PreKeyReplenish`, or `ChatEnvelope`).

### MoQ Media Broadcasts (`iroh-live`)
- Broadcast path: `scytale/<call_id>/<sender_ep_prefix>`
- Separate tracks: `audio/opus-sframe` and `video/h264-sframe`
- Every MoQ object payload is a self-framing RFC 9605 SFrame packet `[SFrame Header (KID, CTR)][AES-256-GCM Ciphertext][16B Auth Tag]`.
- Unauthenticated or replayed frames are dropped prior to decoding.
