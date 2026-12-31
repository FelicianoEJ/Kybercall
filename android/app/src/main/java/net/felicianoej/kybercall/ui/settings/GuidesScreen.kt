package net.felicianoej.kybercall.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import net.felicianoej.kybercall.ui.theme.LocalKybercallGlassStyle
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors

private enum class GuideShortcut {
    NETWORK,
    STORAGE_MEDIA,
    SECURITY,
    APPEARANCE,
    LOGS,
}

private data class GuideSection(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val body: String,
    val shortcut: GuideShortcut? = null,
    val shortcutLabel: String? = null,
)

private val EVERYDAY_GUIDE_SECTIONS = listOf(
    GuideSection(
        id = "ev-quickstart",
        title = "1. Quick Start in 3 Easy Steps",
        subtitle = "No phone number, no email, no account needed",
        icon = Icons.Default.QrCode2,
        body = "Kybercall works directly between phones with no central company server.\n\n" +
            "• Step 1 — Name your phone: Set any display name you like in Settings.\n" +
            "• Step 2 — Add a contact: Tap the QR code button on the Home screen. Either scan your friend's QR code in person, or copy your Contact Card link and send it to them.\n" +
            "• Step 3 — Verify once (optional, recommended): Tap 'Verify' on a contact and compare the 60-digit Safety Number (or scan each other's Verification QR) so you know 100% nobody tampered with your connection."
    ),
    GuideSection(
        id = "ev-network",
        title = "2. Calling Over Wi-Fi vs Cellular (Easy Setup)",
        subtitle = "Why relay settings matter when you leave home Wi-Fi",
        icon = Icons.Default.Wifi,
        body = "Out of the box, Kybercall starts in 'Zero-Server (LAN & Direct)' mode — great when two phones are on the SAME Wi-Fi router, because zero internet servers are used.\n\n" +
            "When one phone is on cellular data (4G/5G) and the other is on home Wi-Fi, home routers block unsolicited incoming connections. To let your phones find each other anywhere in the world:\n\n" +
            "• Simplest option (recommended for most people): Open Network Connections → create or edit a profile → choose 'Default + Custom Relays' and turn ON 'Public DNS Lookup'. Apply it on BOTH phones.\n" +
            "• Using a friend's custom relay: Ask them to tap 'Share' on their Network Profile and scan or paste the 'kybercall-net://...' link on your phone, then tap Activate.\n" +
            "• Video calls stay awake automatically: While you are on a video call, both phones automatically keep their screens from dimming or locking; voice-only calls still let the screen sleep normally.\n" +
            "• Privacy reassurance: Relays ONLY bounce locked, encrypted packets — they can NEVER read your messages, hear your voice, or see your video.",
        shortcut = GuideShortcut.NETWORK,
        shortcutLabel = "Open Network Connections"
    ),
    GuideSection(
        id = "ev-chat-voice-groups",
        title = "3. Encrypted Chats, Voice Notes & Group Chats",
        subtitle = "Send text, photos, files up to 100 MB, and voice notes — even if offline",
        icon = Icons.Default.Group,
        body = "• 1:1 Chats: Tap any contact to send end-to-end encrypted texts, photos, and documents. Use your normal phone keyboard for emojis.\n" +
            "• Asynchronous Voice Notes: When the message box is empty, tap the Microphone button to record a voice note. Tap Send to encrypt and send it, or Trash to discard.\n" +
            "• Offline Delivery: If your friend's phone is off or has no signal, the message or voice note shows 'Queued' and safely stays encrypted on your phone. The moment either device reconnects, Kybercall delivers it automatically!\n" +
            "• Encrypted Group Chats: Switch to the 'Groups' tab on the Home screen and tap the Add Group button. Pick any paired contacts and name the group. Everyone in the group gets messages, photos, files, and voice notes privately with no central server."
    ),
    GuideSection(
        id = "ev-files-storage",
        title = "4. Photos, Uncompressed Files & Storage Controls",
        subtitle = "Standard / HD / Original quality, 100 MB transfers, and private storage",
        icon = Icons.Default.Lock,
        body = "• Where files are stored: Everything stays private and encrypted inside Kybercall's own vault on your phone — nothing is added to your public Gallery or Downloads folder unless you tap the Save (Download) icon on a photo or file.\n" +
            "• Photo Quality (Your Choice): Pick your default in Storage & Media — Standard (fast & compact), HD (2560 px sharp), or Original (100% uncompressed native file). You can also switch quality with one tap on the preview chip right before sending any photo!\n" +
            "• Automatic Privacy Metadata Removal: Kybercall strips hidden GPS location and camera EXIF metadata from photos by default (losslessly on Original JPEGs so pixels stay untouched).\n" +
            "• Matching Your Friend's Preference: Set your 'Incoming Photo Preference' (Any / Standard / HD / Original) so friends' phones automatically match what you prefer — while still letting anyone override per photo.\n" +
            "• Large Files up to 100 MB: Files over 4 MB are sent as encrypted chunked offers with a quick preview. Set separate Wi-Fi and Cellular auto-download limits (or 'Always ask') so huge files never burn your mobile data unexpectedly.",
        shortcut = GuideShortcut.STORAGE_MEDIA,
        shortcutLabel = "Open Storage, Files & Media Quality"
    ),
    GuideSection(
        id = "ev-security",
        title = "5. Locking the App & Self-Destruct Wipe",
        subtitle = "Protect your phone with fingerprint, face unlock, and panic wipe",
        icon = Icons.Default.Security,
        body = "• Biometric Lock: Turn on 'Require Biometrics / Device PIN' so Kybercall locks whenever you leave the app (immediately or after a timer you choose).\n" +
            "• Block Screenshots: Turn on 'Block Screenshots & Recents Preview' so screenshots and your phone's recent-apps preview stay blank.\n" +
            "• Automated Self-Destruct: Optionally set Kybercall to wipe everything automatically after too many wrong unlock attempts, or if you haven't opened the app for 7–30 days.\n" +
            "• Manual Self-Destruct: In an emergency, tap 'Self-Destruct Everything Now' and type WIPE. This permanently shreds your identity, hardware encryption keys, chats, groups, encrypted file blobs, voice notes, contacts, and settings — leaving a fresh empty app.",
        shortcut = GuideShortcut.SECURITY,
        shortcutLabel = "Open Security & Self-Destruct"
    ),
    GuideSection(
        id = "ev-battery",
        title = "6. Background Notifications & OLED Energy Saver",
        subtitle = "Never miss a message and save battery on OLED screens",
        icon = Icons.Default.Palette,
        body = "• Always-Reachable Mode: Because Kybercall never uses Google Firebase cloud push servers, turn ON 'Always-Reachable Mode' in Settings if you want calls and message alerts to arrive even while Kybercall is minimized or your screen is locked.\n" +
            "• OLED Pitch-Black Mode: In Appearance settings, pick 'OLED' and keep 'Pitch-Black Energy Saver' ON. Almost every pixel turns true #000000 black (physically turned off on OLED phones) while keeping crisp white/gray text and colored outlines.",
        shortcut = GuideShortcut.APPEARANCE,
        shortcutLabel = "Open Appearance & OLED Mode"
    ),
    GuideSection(
        id = "ev-troubleshoot",
        title = "7. Quick Troubleshooting Checklist",
        subtitle = "Fast answers when something doesn't connect",
        icon = Icons.Default.Build,
        body = "• Call or message times out on cellular: Make sure BOTH phones are using a profile with an active relay (green 'Connected' badge in Network Connections) — not 'Zero-Server (LAN)'.\n" +
            "• Message says 'Queued': Your contact's phone is currently offline or asleep. It will send automatically when they open Kybercall or reconnect, or you can tap the bubble to retry immediately.\n" +
            "• Large file says 'Tap to Download' or fails: Large files (> 4 MB) pull directly from the sender's phone over an encrypted P2P stream — tap retry once the sender has Kybercall open (it resumes where it left off!).\n" +
            "• 'Identity Key Changed' warning: Your contact reinstalled Kybercall or ran Self-Destruct, generating a brand-new key. Re-verify their 60-digit Safety Number before calling.\n" +
            "• No notification banners: Check Android App Info → Notifications is allowed and 'Always-Reachable Mode' is enabled in Settings.",
        shortcut = GuideShortcut.LOGS,
        shortcutLabel = "Inspect Developer Logs"
    ),
)

private val TECHNICAL_GUIDE_SECTIONS = listOf(
    GuideSection(
        id = "tech-crypto",
        title = "1. Three-Layer Cryptographic Stack",
        subtitle = "libsignal v0.110.0 PQXDH + Double Ratchet + RFC 9605 SFrame + QUIC TLS 1.3",
        icon = Icons.Default.Lock,
        body = "Kybercall enforces defense-in-depth with zero trust in any relay or transport server:\n\n" +
            "• Layer 1 — Signal Protocol (`signalapp/libsignal` v0.110.0): Offline pairing ContactCards embed each peer's Curve25519 IdentityKey, SignedPreKey, and ML-KEM-1024 (Kyber1024) last-resort prekey. Session setup runs PQXDH (post-quantum XDH) followed by Double Ratchet + SPQR for every chat message, group message, file offer, call offer/answer, and mid-call media key rotation.\n" +
            "• Layer 2 — RFC 9605 SFrame Media Encryption (`kybercall-media`): Live Opus/WB-PCM audio and Annex-B H.264 video frames are encrypted end-to-end with AES-256-GCM SFrame keys negotiated inside Signal `CallOffer`/`CallAnswer` envelopes and carried over `moq-lite-07` (`ALPN /kybercall/moq/1`). Monotonic frame counters block replay; mid-call key rotation bumps Key ID (KID) over the Double Ratchet.\n" +
            "• Layer 3 — Iroh QUIC TLS 1.3 + Channel Binding: Every QUIC peer is cryptographically addressed by its Ed25519 `EndpointId`. `CallOffer`/`CallAnswer` bind the Signal IdentityKey, Iroh `EndpointId`, and 32-byte nonces via HMAC-SHA256 channel binding MACs (`kybercall-crypto`)."
    ),
    GuideSection(
        id = "tech-transport",
        title = "2. Iroh QUIC, NAT Traversal, Relays & Video Wake Policy",
        subtitle = "Cellular CGNAT ↔ home NAT, Android DNS64 JNI, and screen-awake guarantees",
        icon = Icons.Default.Hub,
        body = "• Zero-Restart Live Relay Hot-Reload: Iroh initializes with `RelayMode::Custom(RelayMap::empty())` when in Zero-Server mode so its dormant `RelayTransport` can insert/remove relay URLs and credentials at runtime via `endpoint.insert_relay()` / `remove_relay()` with zero process restart.\n" +
            "• NAT Traversal & QAD: Peers first establish a rendezvous path through any shared HTTPS WebSocket Iroh relay, then perform UDP hole-punching assisted by QUIC Address Discovery (QAD, default UDP 7842) to upgrade transparently to direct P2P UDP.\n" +
            "• Android DNS64 JNI Bridge: On IPv6-only cellular carriers (NAT64/DNS64), `KybercallAndroidJni` registers the JVM & `ApplicationContext` with `iroh::dns::install_android_jni_context` so `n0-dns-resolver` queries Android `ConnectivityManager` resolvers instead of failing on `127.0.0.1`.\n" +
            "• Video Call Screen-Awake (`CallWindowPolicy`): Video calls (`DIALING`/`RINGING`/`CONNECTING_MEDIA`/`ACTIVE`) apply `FLAG_KEEP_SCREEN_ON` across `MainActivity`, `IncomingCallActivity`, and `ActiveCallScreen` (`View.keepScreenOn`), paired with synchronous `setShowWhenLocked`/`setTurnScreenOn` and a foreground `PARTIAL_WAKE_LOCK` in `KybercallCallService` so neither caller nor callee dims/locks mid-call.",
        shortcut = GuideShortcut.NETWORK,
        shortcutLabel = "Configure Relays & Discovery"
    ),
    GuideSection(
        id = "tech-relay-auth",
        title = "3. Relay Authentication, RCAN & Custom Signaling",
        subtitle = "Iroh Services API keys, Bearer tokens, Nostr blinded tags, and SOCKS5",
        icon = Icons.Default.Wifi,
        body = "• Iroh Services API Key (RCAN): Providing an `iroh-services` key (`services...` or Ed25519 PEM) NEVER transmits the raw secret over the network. Instead, `kybercall-signaling` mints an EndpointId-scoped RCAN `RelayCap::Use` bearer token locally on-device for the relay WebSocket upgrade.\n" +
            "• Static Bearer Token: Sends `Authorization: Bearer <token>` on custom reverse-proxied relays.\n" +
            "• QAD Port Override: Leave blank for standard UDP 7842, specify a custom port, or set `0` for HTTPS-only relays behind TCP-only load balancers.\n" +
            "• Redacted vs Full Exports: `kybercall-net://profile?v=1&d=...` supports exporting redacted profiles (stripping relay secrets & sensitive HTTP headers like `Authorization` / `X-API-Key`) for safe sharing.\n" +
            "• Optional Signaling & Tor: Add Nostr `wss://` or custom WebSocket relays (with custom HTTP headers) using hourly rotated HKDF blinded ring tags and single-use ephemeral secp256k1 keys. Enable `Force Relay Only` to hide device IPs from peers, or configure `socks5h://127.0.0.1:9050` for Orbot/Tor.",
        shortcut = GuideShortcut.NETWORK,
        shortcutLabel = "Edit Network Profiles"
    ),
    GuideSection(
        id = "tech-files-media",
        title = "4. Chunked E2EE File Transfer (/kybercall/file/1) & Media Policy",
        subtitle = "256 KiB AES-256-GCM chunks, KCFT v1 resume, EXIF stripping, and peer hints",
        icon = Icons.Default.Lock,
        body = "• Inline vs Chunked Thresholds: Attachments ≤ 4 MiB travel inline inside SQLCipher (`chat_attachments`/`group_attachments`) and Signal `ChatEnvelope` (`MAX_CHAT_ATTACHMENT_BYTES = 24 MiB`, `MAX_WIRE_FRAME_BYTES = 32 MiB`). Files > 4 MiB up to 100 MiB switch automatically to streaming chunked E2EE transfer.\n" +
            "• Per-Chunk AEAD (`kybercall-crypto/src/file_cipher.rs`): Files are encrypted in 256 KiB plaintext chunks with AES-256-GCM using XOR-derived nonces (`base_nonce ^ chunk_index_be64`), AAD binding `transfer_id || chunk_index || total_chunks`, and a whole-file SHA-256 digest. Ciphertext blobs live in app-private `filesDir/e2ee_blobs/<transfer_id>.enc` with keys stored inside SQLCipher `file_transfers`.\n" +
            "• `/kybercall/file/1` Pull Protocol (`KCFT` v1): Sender emits a compact Signal `ChatEnvelope` FileOffer (`file_transfer_id`, `file_key`, `file_nonce`, `file_sha256`, `file_chunk_size`, optional ≤ 32 KB `file_preview_jpeg`). Receiver authenticates pulls with `HMAC-SHA256(file_key, \"kybercall-file-pull-v1:\" || transfer_id || start_chunk)` plus EndpointId membership validation, supporting O(1) seek chunk resume and zero-OOM streaming decryption (`decrypt_message_attachment_to_file`).\n" +
            "• Photo Pipeline & Advisory Peer Hints: `ChatAttachmentPreparation` corrects EXIF orientation (`ExifInterface`) on Standard/HD re-encodes and strips EXIF/IPTC/COM losslessly (`JpegExifStripper`) on Original JPEGs while preserving ICC profiles (`APP2`). Incoming quality preferences propagate via `PeerMediaPreference` broadcasts and piggybacked `ChatEnvelope.sender_preferred_photo_quality`, evaluated by `MediaPolicyEvaluator`.",
        shortcut = GuideShortcut.STORAGE_MEDIA,
        shortcutLabel = "Open Storage, Files & Media Quality"
    ),
    GuideSection(
        id = "tech-groups-queue",
        title = "5. Serverless Group Mesh & Asynchronous Offline Queue",
        subtitle = "Pairwise Signal fan-out, AAC-LC voice notes, and SQLCipher pending_deliveries",
        icon = Icons.Default.Group,
        body = "• Pairwise Group Fan-Out: Kybercall has zero group coordinator servers. Creating a group generates a UUID `group_id` and fans out `ChatEnvelope` protobuf payloads (carrying `group_id`, `group_name`, and `group_member_peer_ids`) individually over each member's Signal PQXDH + Double Ratchet session.\n" +
            "• Resilient Roster Discovery: Every group content envelope includes the roster so a peer who was offline during initial group creation (`is_group_control=true, action=\"sync\"`) automatically materializes the group upon receiving the first message.\n" +
            "• Voice Notes: Android `MediaRecorder` captures mono 24 kHz / 32 kbps AAC-LC `.m4a` (`audio/mp4`, capped at 180s / ~720 KB), encrypts it inside Signal `ChatEnvelope` with `voice_duration_ms`, persists it inside SQLCipher (`chat_attachments` / `group_attachments`), and shreds temp files on stop.\n" +
            "• Offline Queue (`pending_deliveries`): If QUIC dialing fails, `deliver_control_envelope_to_peer` aborts BEFORE advancing the Double Ratchet (when no external relay is configured) and records `(target_peer_id, message_id, group_id)` in SQLCipher. Queued items auto-flush on: (a) incoming authenticated QUIC connection from that peer's `EndpointId`, (b) Iroh home-relay reconnect, (c) Android `ConnectivityManager` network change, or (d) app foreground resume."
    ),
    GuideSection(
        id = "tech-vault-wipe",
        title = "6. Key Custody, Biometrics & Forensic Self-Destruct",
        subtitle = "StrongBox/TEE AES-256-GCM KEK, SQLCipher WAL, BiometricPrompt & 2-pass shredding",
        icon = Icons.Default.Security,
        body = "• At-Rest Encryption: A random 256-bit SQLCipher vault key is wrapped with a non-exportable AES-256-GCM KEK inside Android Keystore (StrongBox hardware security module when present, otherwise hardware TEE). Raw SQLCipher key bytes are zeroized on the JVM heap immediately after `KybercallEngine.open(...)`.\n" +
            "• Pure-Rust SQLCipher Crypto Provider: Uses custom pure-Rust AES-256-CBC + HMAC-SHA512 + PBKDF2 (`kybercall-storage/src/sqlcipher_provider.rs`) with zero OpenSSL/Perl build dependencies and 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`).\n" +
            "• Biometrics, Screen Shield & Cache Hygiene: AndroidX `BiometricPrompt` supports `BIOMETRIC_STRONG | DEVICE_CREDENTIAL` (API 30+) / `BIOMETRIC_WEAK | DEVICE_CREDENTIAL` (API 26–29), paired with `FLAG_SECURE` and automatic forensic shredding of `cache/attachments/` & `cache/staging/` on lock/background.\n" +
            "• Self-Destruct Sequence: (1) Terminates active call/media hardware & foreground services, (2) cancels all notifications, (3) awaits `KybercallEngine.shutdown()` closing Iroh & SQLCipher handles, (4) executes 2-pass `SecureRandom` + zero overwrite with `fsync()` before unlinking `kybercall_vault.sqlite` (`-wal`, `-shm`, `-journal`), `e2ee_blobs/`, cached attachments, staging files, voice note buffers, custom wallpapers, and logs, (5) calls `KeyStore.deleteEntry(\"net.felicianoej.kybercall.vault.kek.v1\")` and clears DataStore + SharedPreferences, (6) re-bootstraps a blank identity.",
        shortcut = GuideShortcut.SECURITY,
        shortcutLabel = "Open Security & Self-Destruct"
    ),
    GuideSection(
        id = "tech-diagnostics",
        title = "7. Developer Logs & Diagnostics",
        subtitle = "Interpreting Rust tracing + Android pipeline events",
        icon = Icons.Default.Terminal,
        body = "• Unified Rolling Log Store: Captures both `[Rust]` (`kybercall_core`, `kybercall_signaling`, `iroh`, `moq_net`) and `[Android]` (`KybercallRepo`, `KybercallVideo`, `KybercallAudio`, `KybercallCall`) logs into a size-capped rolling file with live search and level/source filters.\n" +
            "• Key Log Signatures:\n" +
            "  - `iroh home relay connected: <url>` → Relay WebSocket + auth succeeded.\n" +
            "  - `authentication denied` → Check RCAN API key or Bearer token in Network Connections.\n" +
            "  - `dialed_relays=[...] local_relays=[...]` → Shows exact relays attempted on timeout.\n" +
            "  - `flushing N queued offline item(s)` → Async offline voice/message queue draining automatically.\n" +
            "  - `file pull authenticated transfer=...` → Chunked E2EE `/kybercall/file/1` streaming active.\n" +
            "  - `H.264 decoder started: c2.*` → Hardware MediaCodec pipeline verified; use H.264 Loopback Diagnostic in Settings to benchmark local encoder/decoder health.",
        shortcut = GuideShortcut.LOGS,
        shortcutLabel = "Open Logs & Query Viewer"
    ),
)

/**
 * Dual-track In-App How-To Guides accessible from Settings:
 * - **Everyday Guide**: Plain-English setup, calling, files/photos, voice notes, groups, and safety walkthroughs.
 * - **Technical Deep-Dive**: Cryptography, NAT/relay internals, RCAN auth, chunked E2EE file transfers, offline queues, and forensics.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuidesScreen(
    onOpenNetworkConnections: () -> Unit,
    onOpenStorageMedia: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenDeveloperLogs: () -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val glass = LocalKybercallGlassStyle.current
    var selectedTrack by remember { mutableIntStateOf(0) }
    val sections = if (selectedTrack == 0) EVERYDAY_GUIDE_SECTIONS else TECHNICAL_GUIDE_SECTIONS
    var expandedId by remember(selectedTrack) { mutableStateOf(sections.first().id) }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = cs.onBackground,
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = {
                    Column {
                        Text("How-To Guides")
                        Text(
                            text = if (selectedTrack == 0) "Plain-English Everyday Setup" else "Technical Architecture & Internals",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(
                selectedTabIndex = selectedTrack,
                containerColor = when {
                    glass.isPitchBlackOled -> Color.Black
                    glass.enabled -> glass.barFill.copy(alpha = glass.barFill.alpha * 0.72f)
                    else -> cs.surface
                }
            ) {
                Tab(
                    selected = selectedTrack == 0,
                    onClick = { selectedTrack = 0 },
                    text = { Text("Everyday Guide") }
                )
                Tab(
                    selected = selectedTrack == 1,
                    onClick = { selectedTrack = 1 },
                    text = { Text("Technical Deep-Dive") }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                KybercallGlassCard(
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = cs.primary)
                        Text(
                            text = if (selectedTrack == 0) {
                                "New to peer-to-peer private calling? Tap any topic below for simple step-by-step instructions and direct shortcuts."
                            } else {
                                "Engineering reference covering libsignal PQXDH, SFrame over MoQ, Iroh relays/QAD/RCAN, pairwise group fan-out, and vault forensics."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                    }
                }

                sections.forEach { section ->
                    val expanded = expandedId == section.id
                    KybercallGlassCard(
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedId = if (expanded) "" else section.id
                                }
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = section.icon,
                                    contentDescription = null,
                                    tint = cs.primary
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = section.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface
                                    )
                                    Text(
                                        text = section.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (expanded) "Collapse" else "Expand",
                                    tint = cs.onSurfaceVariant
                                )
                            }

                            AnimatedVisibility(
                                visible = expanded,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically()
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(
                                        text = section.body,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurface
                                    )
                                    if (section.shortcut != null && section.shortcutLabel != null) {
                                        OutlinedButton(
                                            onClick = {
                                                when (section.shortcut) {
                                                    GuideShortcut.NETWORK -> onOpenNetworkConnections()
                                                    GuideShortcut.STORAGE_MEDIA -> onOpenStorageMedia()
                                                    GuideShortcut.SECURITY -> onOpenSecuritySettings()
                                                    GuideShortcut.APPEARANCE -> onOpenAppearance()
                                                    GuideShortcut.LOGS -> onOpenDeveloperLogs()
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(section.shortcutLabel)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
