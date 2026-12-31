# Kybercall Privacy Policy

**Effective Date:** December 30, 2026  
**Application:** Kybercall (`net.felicianoej.kybercall`)  
**Website:** https://www.felicianoej.net/  
**Source Repository:** https://github.com/FelicianoEJ/Kybercall

---

## The Short Version

**We collect nothing because we run nothing.**

Kybercall is a serverless, peer-to-peer (P2P) voice, video, messaging, group chat, and file transfer application. The developers of Kybercall do **not** operate central accounts, message brokers, push notification servers, analytics pipelines, or ad networks. Your conversations, keys, contacts, and files stay strictly on your device and travel end-to-end encrypted directly between you and the peers you explicitly pair with.

---

## 1. Data We Do NOT Collect

Kybercall **never** collects, transmits to the developers, sells, or shares:

- Phone numbers, email addresses, real names, or account credentials (none are required to use Kybercall)
- Your phone's system Contacts list
- Messages, group chats, voice notes, photos, files, call audio, or call video
- Cryptographic keys, Signal Safety Numbers, or your SQLCipher vault contents
- Analytics, telemetry, advertising IDs, behavioral tracking, or third-party crash-reporting SDK data
- Google Firebase Cloud Messaging (FCM) push tokens (Kybercall includes **zero** Google Play Services / Firebase telemetry or push dependencies)

---

## 2. Data Stored Locally on Your Device

Everything Kybercall stores remains exclusively on your phone inside app-private storage (`android:allowBackup="false"` — excluded from cloud backups):

- **Encrypted Vault (`filesDir/kybercall_vault.sqlite`)**: Contacts, display aliases, Signal PQXDH/Double Ratchet sessions, chat/group history, voice notes, inline attachments (`≤ 4 MiB`), offline delivery queue (`pending_deliveries`), chunked file transfer keys, call logs, and network profiles — encrypted at rest with **SQLCipher AES-256** using a 256-bit key wrapped by your device's hardware **Android Keystore (StrongBox / TEE)**.
- **Encrypted Large-File Blobs (`filesDir/e2ee_blobs/*.enc`)**: Files larger than `4 MiB` (up to `100 MiB`) are encrypted chunk-by-chunk with **AES-256-GCM** before touching disk.
- **Temporary Staging & Export Cache (`cacheDir/staging/`, `cacheDir/attachments/`)**: Used briefly when preparing uploads or handing a file to an external viewer via `FileProvider`. Staging files are overwritten and deleted immediately after encryption; export caches are **automatically shredded on vault lock/background** (configurable in **Settings → Storage, Files & Media Quality**) and can be shredded on demand at any time.
- **Optional Local Developer Logs**: If enabled under **Settings → Developer → Developer Logs**, diagnostic events are kept in a size-capped rolling file strictly on your device. Logs are never uploaded automatically — you choose if and when to inspect, clear, or share them.
- **Explicit Public Exports (`Pictures/Kybercall/`, `Downloads/Kybercall/`)**: Kybercall **never** automatically writes received photos or files to your phone's public Gallery or Downloads folder. Files only leave encrypted storage if you explicitly tap **Save to Gallery / Downloads** or **Share**.

### Complete Erasure (Self-Destruct Wipe)
At any time under **Settings → Security & Self-Destruct**, you can trigger a manual wipe (or configure automatic wipes after failed biometric/PIN attempts or prolonged inactivity). Self-Destruct performs a 2-pass `SecureRandom` + zero overwrite with `fsync()` across the vault, encrypted blobs, caches, voice buffers, wallpapers, and logs, deletes the Android Keystore hardware key (`net.felicianoej.kybercall.vault.kek.v1`), and clears all app preferences.

---

## 3. Photo Metadata (EXIF) Privacy

By default, Kybercall strips hidden EXIF/GPS location, camera serial numbers, IPTC tags, and JPEG comments from outgoing photos:
- **Standard** and **HD** tiers normalize orientation and re-encode pixels with zero EXIF metadata.
- **Original (Uncompressed)** mode applies lossless container-level stripping (`APP1`, `APP13`, `COM`) on JPEGs when **Strip EXIF Metadata** is enabled, removing tracking metadata without touching a single pixel block.

---

## 4. Network Connections & Third-Party Relays (Your Choice)

By default, Kybercall starts in **`Zero-Server (LAN & Direct)`** mode and contacts **zero** external servers.

If you choose to configure or enable external networking options in **Settings → Network Connections**, understand the network-level metadata trade-offs:

1. **Direct P2P Hole-Punching (Default when connected)**: Like all direct P2P protocols, connecting directly over UDP reveals your IP address to the specific paired peer you are communicating with. If you wish to hide your IP address from peers, enable **Force Relay Only** and/or configure a **SOCKS5 proxy** (such as Tor/Orbot) in your active Network Profile.
2. **Iroh Relays (Public, Community, or Self-Hosted)**: Relays forward end-to-end encrypted QUIC packets when NAT/firewalls block direct UDP. A relay operator can observe connecting IP addresses, packet sizes/timing, and 32-byte Iroh `EndpointId`s, **never** call audio/video, chat text, attachments, or Signal keys. If you supply an `Iroh Services API Key`, the secret never leaves your phone — Kybercall mints an `EndpointId`-scoped RCAN token locally.
3. **Peer Discovery (`Public DNS / Pkarr` or Custom Pkarr)**: Only active if you explicitly turn it ON. Publishes your signed `EndpointId` → home-relay mapping so paired peers on different relays can locate each other.
4. **Optional Signaling Relays (Nostr `wss://` / Custom WebSocket)**: Only active if you explicitly add them. Nostr envelopes are signed with single-use ephemeral keys and addressed to hourly rotated HKDF blinded tags so relays cannot build a persistent social graph.

Any third-party relay or discovery server you choose to enter is operated independently under that operator's own privacy policy. You can self-host 100% of your own relays or run purely on LAN/VPN with zero third-party infrastructure.

---

## 5. Android Permissions Explained

| Permission | Why Kybercall Requests It |
| :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | Peer-to-peer QUIC transport, LAN mDNS discovery, Wi-Fi vs. Cellular auto-download policy, and seamless network handover |
| `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `BLUETOOTH_CONNECT` | Live encrypted voice/video calls, acoustic echo cancellation, Bluetooth headset routing, and asynchronous voice notes |
| `CAMERA` | Live encrypted video calls and scanning ContactCard / Safety Number / Network Profile QR codes |
| `MANAGE_OWN_CALLS`, `POST_NOTIFICATIONS`, `USE_FULL_SCREEN_INTENT`, `WAKE_LOCK`, `VIBRATE` | Native Android `CallStyle` incoming ringing (including over the lockscreen) and local incoming message notifications without Google FCM |
| `FOREGROUND_SERVICE*` | Keeps active calls, mic/camera pipelines, and optional **Always-Reachable Mode** alive without cloud push servers |

---

## 6. Children's Privacy

Kybercall does not collect personal information from anyone, including children under 13 (or the applicable digital consent age in your jurisdiction).

---

## 7. Changes & Contact

Because Kybercall is open-source software, any change to this Privacy Policy is publicly tracked in Git history at https://github.com/FelicianoEJ/Kybercall. Questions or privacy inquiries can be opened via GitHub Issues or sent via https://www.felicianoej.net/.
