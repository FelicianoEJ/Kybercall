use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use iroh::endpoint::Connection;
use iroh::{Endpoint, EndpointAddr};
use libsignal_protocol::{
    CiphertextMessage, CiphertextMessageType, IdentityKey, PreKeySignalMessage,
    SignalMessage, SignalProtocolError, message_decrypt, message_encrypt, process_prekey_bundle,
};
use prost::Message;
use rand::{RngCore, TryRngCore, rngs::OsRng};
use scytale_crypto::{
    CallMediaSecret, DEFAULT_DEVICE_ID, SafetyNumber, compute_channel_binding_mac,
    compute_safety_number, derive_blinded_ring_tag, generate_local_identity,
    peer_id_from_identity_key, protocol_address_for_identity, verify_channel_binding_mac,
    verify_scannable_safety_number,
};
use scytale_media::{EncryptedMoqSession, MOQ_MEDIA_ALPN};
use scytale_signaling::proto::{
    CallAnswer, CallHangup, CallMediaKeyRotate, CallOffer, CallStateUpdate, CiphertextKind,
    ControlMessage, HangupReason, WireEnvelope, control_message::Payload,
};
use scytale_signaling::{
    CONTROL_ALPN, EndpointProbeResult, build_iroh_endpoint, build_signaling_providers,
    dial_control_peer, endpoint_id_from_bytes, export_contact_card_uri, hot_reload_iroh_relays,
    parse_contact_card_uri, probe_endpoint_url, recv_wire_envelope, send_wire_envelope,
};
use scytale_storage::{
    CallLogRecord, ContactRecord, IrohRelayPolicy, LocalDeviceRecord, NetworkProfile, ScytaleVault,
    SignalingBackendKind, TrustState,
};
use futures_util::FutureExt;
use tokio_util::sync::CancellationToken;
use tracing::{debug, info, warn};
use uuid::Uuid;

use crate::call_fsm::ActiveCallContext;
use crate::error::{CoreError, CoreResult};
use crate::events::{
    CallNetworkMetrics, CallPhase, CoreEventSink, IncomingCallOffer, NoopEventSink,
};

/// Cross-platform Scytale core engine owning the encrypted SQLCipher vault,
/// `libsignal` sessions, live Iroh QUIC endpoint, runtime-reconfigurable network profiles,
/// hardened Call FSM, and SFrame-encrypted `moq-lite-07` media sessions.
pub struct ScytaleCore {
    vault: ScytaleVault,
    endpoint: Endpoint,
    active_profile: RwLock<NetworkProfile>,
    active_call: Mutex<Option<ActiveCallContext>>,
    /// Dedicated lock-free termination slot mirroring the active call's `AtomicBool`
    /// so `hangup_call_immediate` NEVER contends on async locks or FSM queues.
    active_terminated: RwLock<Option<Arc<AtomicBool>>>,
    /// Optional peer address overrides (for LAN direct IP or loopback tests).
    peer_addr_hints: RwLock<HashMap<String, EndpointAddr>>,
    /// Serializes Signal ratchet mutations cleanly across concurrent streams.
    signal_lock: Mutex<()>,
    sink: RwLock<Arc<dyn CoreEventSink>>,
    shutdown: CancellationToken,
}

impl ScytaleCore {
    /// Opens an encrypted SQLCipher vault at `db_path`, bootstraps local Signal + Iroh keys
    /// on first launch, binds the Iroh endpoint strictly according to the stored `NetworkProfile`,
    /// and starts the background control + MoQ accept loop.
    pub async fn open<P: AsRef<Path>>(
        db_path: P,
        vault_key: &[u8],
        default_display_name: &str,
        enable_mdns_override: Option<bool>,
    ) -> CoreResult<Arc<Self>> {
        let vault = ScytaleVault::open(db_path, vault_key)?;
        Self::from_vault(vault, default_display_name, enable_mdns_override).await
    }

    /// Opens an in-memory encrypted SQLCipher vault (ideal for unit & loopback tests).
    pub async fn open_in_memory(
        vault_key: &[u8],
        default_display_name: &str,
        enable_mdns_override: Option<bool>,
    ) -> CoreResult<Arc<Self>> {
        let vault = ScytaleVault::open_in_memory(vault_key)?;
        Self::from_vault(vault, default_display_name, enable_mdns_override).await
    }

    async fn from_vault(
        vault: ScytaleVault,
        default_display_name: &str,
        enable_mdns_override: Option<bool>,
    ) -> CoreResult<Arc<Self>> {
        let local = match vault.load_local_device()? {
            Some(existing) => existing,
            None => {
                let generated = generate_local_identity(16)?;
                let mut iroh_secret = [0u8; 32];
                OsRng.unwrap_err().fill_bytes(&mut iroh_secret);
                vault.initialize_local_device(default_display_name, iroh_secret, &generated)?
            }
        };

        let mut profile = vault.get_active_network_profile()?;
        if let Some(mdns) = enable_mdns_override {
            profile.discovery.enable_mdns = mdns;
        }

        let endpoint = build_iroh_endpoint(
            local.iroh_secret_key,
            &profile,
            vec![MOQ_MEDIA_ALPN.to_vec()],
        )
        .await?;

        let core = Arc::new(Self {
            vault,
            endpoint,
            active_profile: RwLock::new(profile),
            active_call: Mutex::new(None),
            active_terminated: RwLock::new(None),
            peer_addr_hints: RwLock::new(HashMap::new()),
            signal_lock: Mutex::new(()),
            sink: RwLock::new(Arc::new(NoopEventSink)),
            shutdown: CancellationToken::new(),
        });

        core.spawn_accept_loop();
        Ok(core)
    }

    pub fn set_event_sink(&self, sink: Arc<dyn CoreEventSink>) {
        *self.sink.write().expect("sink rwlock") = sink;
    }

    fn emit_sink(&self) -> Arc<dyn CoreEventSink> {
        self.sink.read().expect("sink rwlock").clone()
    }

    pub fn local_device(&self) -> CoreResult<LocalDeviceRecord> {
        self.vault
            .load_local_device()?
            .ok_or_else(|| CoreError::NotInitialized("local_device".into()))
    }

    pub fn update_display_name(&self, name: &str) -> CoreResult<()> {
        self.vault.update_display_name(name.trim())?;
        Ok(())
    }

    pub fn local_peer_id(&self) -> CoreResult<String> {
        let pair = self.vault.load_identity_key_pair()?;
        Ok(peer_id_from_identity_key(pair.identity_key()))
    }

    pub fn local_endpoint_addr(&self) -> EndpointAddr {
        self.endpoint.addr()
    }

    pub fn local_endpoint_id_hex(&self) -> String {
        hex::encode(self.endpoint.id().as_bytes())
    }

    pub fn register_peer_direct_addr(&self, peer_id: &str, addr: EndpointAddr) {
        self.peer_addr_hints
            .write()
            .expect("hints rwlock")
            .insert(peer_id.to_string(), addr);
    }

    // ---- Runtime-Extensible Network Profiles & Server Management ----

    pub fn list_network_profiles(&self) -> CoreResult<Vec<(NetworkProfile, bool)>> {
        Ok(self.vault.list_network_profiles()?)
    }

    pub fn get_active_network_profile(&self) -> NetworkProfile {
        self.active_profile.read().expect("profile rwlock").clone()
    }

    /// Saves a user-configured `NetworkProfile` into SQLCipher and hot-reloads Iroh relays
    /// immediately if `make_active` is true — zero restart, zero build-time server lock-in.
    pub async fn save_and_apply_network_profile(
        &self,
        profile: NetworkProfile,
        make_active: bool,
    ) -> CoreResult<()> {
        profile.validate()?;
        self.vault
            .save_network_profile(&profile, make_active, now_ms())?;
        if make_active {
            let prev = self.get_active_network_profile();
            hot_reload_iroh_relays(
                &self.endpoint,
                &prev.iroh_relay_policy,
                &profile.iroh_relay_policy,
            )
            .await?;
            *self.active_profile.write().expect("profile rwlock") = profile;
        }
        Ok(())
    }

    pub async fn activate_network_profile(&self, profile_id: &str) -> CoreResult<NetworkProfile> {
        let prev = self.get_active_network_profile();
        let next = self.vault.set_active_network_profile(profile_id)?;
        hot_reload_iroh_relays(
            &self.endpoint,
            &prev.iroh_relay_policy,
            &next.iroh_relay_policy,
        )
        .await?;
        *self.active_profile.write().expect("profile rwlock") = next.clone();
        Ok(next)
    }

    pub fn delete_network_profile(&self, profile_id: &str) -> CoreResult<()> {
        self.vault.delete_network_profile(profile_id)?;
        Ok(())
    }

    pub fn import_network_profile_uri(&self, uri_or_json: &str) -> CoreResult<NetworkProfile> {
        let profile = NetworkProfile::from_uri_or_json(uri_or_json)?;
        self.vault.save_network_profile(&profile, false, now_ms())?;
        Ok(profile)
    }

    pub fn export_network_profile_uri(&self, profile_id: &str) -> CoreResult<String> {
        let profiles = self.vault.list_network_profiles()?;
        let found = profiles
            .into_iter()
            .find(|(p, _)| p.id == profile_id)
            .map(|(p, _)| p)
            .ok_or_else(|| CoreError::InvalidState(format!("profile '{profile_id}' not found")))?;
        Ok(found.to_share_uri()?)
    }

    pub async fn probe_endpoint(
        &self,
        url: &str,
        kind: Option<SignalingBackendKind>,
    ) -> EndpointProbeResult {
        probe_endpoint_url(url, kind, Duration::from_secs(5)).await
    }

    pub async fn notify_network_changed(&self) {
        self.endpoint.network_change().await;
    }

    // ---- Contacts, Pairing & Safety Numbers ----

    /// Exports this device's pairing URI (`scytale://pair?v=1&d=...`) with optional peer relay hints
    /// drawn from the currently active `NetworkProfile`.
    pub fn export_contact_card(&self, compact: bool) -> CoreResult<String> {
        let local = self.local_device()?;
        let spk = self.vault.load_active_signed_prekey()?;
        let kpk = self.vault.load_active_kyber_prekey()?;

        let profile = self.get_active_network_profile();
        let mut relay_hints: Vec<String> = profile
            .signaling_endpoints
            .iter()
            .filter(|e| e.enabled && e.kind != SignalingBackendKind::DirectPeerOnly)
            .map(|e| e.url.clone())
            .take(3)
            .collect();
        match &profile.iroh_relay_policy {
            IrohRelayPolicy::CustomOnly { relays } | IrohRelayPolicy::DefaultPlusCustom { relays } => {
                for r in relays.iter().filter(|r| r.enabled).take(2) {
                    relay_hints.push(r.url.clone());
                }
            }
            IrohRelayPolicy::Disabled => {}
        }

        let mut pair_tag_secret = [0u8; 32];
        OsRng.unwrap_err().fill_bytes(&mut pair_tag_secret);

        Ok(export_contact_card_uri(
            &local,
            *self.endpoint.id().as_bytes(),
            &spk,
            &kpk,
            relay_hints,
            pair_tag_secret,
            compact,
        )?)
    }

    /// Imports a peer's `scytale://pair?...` URI, stores the contact in SQLCipher,
    /// and initializes the post-quantum `libsignal` PQXDH session immediately when the
    /// full Kyber1024 prekey is embedded in the card.
    pub fn import_contact_card(
        &self,
        uri: &str,
        alias_override: Option<&str>,
    ) -> CoreResult<ContactRecord> {
        let parsed = parse_contact_card_uri(uri)?;
        let record = parsed.to_contact_record(alias_override, now_ms());
        self.vault.upsert_contact(&record)?;

        if parsed.kyber_prekey.is_some() {
            let bundle = parsed.to_pre_key_bundle()?;
            let _guard = self.signal_lock.lock().expect("signal mutex");
            let local_pair = self.vault.load_identity_key_pair()?;
            let local_addr =
                protocol_address_for_identity(local_pair.identity_key(), DEFAULT_DEVICE_ID)?;
            let remote_key = IdentityKey::decode(&record.identity_key)?;
            let remote_addr = protocol_address_for_identity(&remote_key, record.device_id)?;
            let mut stores = self.vault.signal_stores();
            let mut rng = OsRng.unwrap_err();
            process_prekey_bundle(
                &remote_addr,
                &local_addr,
                &mut stores.session,
                &mut stores.identity,
                &bundle,
                SystemTime::now(),
                &mut rng,
            )
            .now_or_never()
            .expect("SQLCipher Signal store resolves synchronously")?;
        }

        Ok(record)
    }

    pub fn list_contacts(&self) -> CoreResult<Vec<ContactRecord>> {
        Ok(self.vault.list_contacts()?)
    }

    pub fn list_call_history(&self, limit: usize) -> CoreResult<Vec<CallLogRecord>> {
        Ok(self.vault.list_call_history(limit)?)
    }

    /// Computes the symmetric 60-digit + scannable QR Signal Safety Number for `peer_id`.
    pub fn get_safety_number(&self, peer_id: &str) -> CoreResult<(SafetyNumber, TrustState)> {
        let contact = self
            .vault
            .get_contact(peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.to_string()))?;
        let local_pair = self.vault.load_identity_key_pair()?;
        let remote_key = IdentityKey::decode(&contact.identity_key)?;
        let sn = compute_safety_number(local_pair.identity_key(), &remote_key)?;
        Ok((sn, contact.trust_state))
    }

    /// Verifies a scanned peer Safety Number QR code and persists `TrustState::Verified` on match.
    pub fn verify_safety_number_qr(&self, peer_id: &str, scanned_bytes: &[u8]) -> CoreResult<bool> {
        let contact = self
            .vault
            .get_contact(peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.to_string()))?;
        let local_pair = self.vault.load_identity_key_pair()?;
        let remote_key = IdentityKey::decode(&contact.identity_key)?;
        let matched =
            verify_scannable_safety_number(local_pair.identity_key(), &remote_key, scanned_bytes)?;
        if matched {
            self.vault
                .set_contact_trust_state(peer_id, TrustState::Verified, Some(now_ms()))?;
        }
        Ok(matched)
    }

    /// Marks a contact verified after verbal/in-person 60-digit comparison.
    pub fn mark_contact_verified(&self, peer_id: &str, verified: bool) -> CoreResult<()> {
        let next = if verified {
            TrustState::Verified
        } else {
            TrustState::Unverified
        };
        self.vault
            .set_contact_trust_state(peer_id, next, verified.then(now_ms))?;
        Ok(())
    }

    /// Explicitly approves a changed remote `IdentityKey` after re-checking Safety Numbers.
    pub fn approve_identity_change(&self, peer_id: &str, new_identity_key: &[u8]) -> CoreResult<()> {
        let contact = self
            .vault
            .get_contact(peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.to_string()))?;
        self.vault
            .approve_identity_change(peer_id, contact.device_id, new_identity_key, now_ms())?;
        Ok(())
    }

    // ---- 1:1 Encrypted Calling ----

    /// Initiates a 1:1 E2EE voice or video call secured with `libsignal` + RFC 9605 SFrame over MoQ.
    pub async fn start_call(self: &Arc<Self>, peer_id: &str, with_video: bool) -> CoreResult<String> {
        let contact = self
            .vault
            .get_contact(peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.to_string()))?;
        if contact.trust_state == TrustState::IdentityChanged {
            return Err(CoreError::UntrustedIdentity {
                peer_id: peer_id.to_string(),
            });
        }

        let call_id = Uuid::new_v4().to_string();
        let tx_secret = CallMediaSecret::generate();
        let mut offer_nonce = [0u8; 32];
        let mut moq_auth_token = vec![0u8; 32];
        let mut rng = OsRng.unwrap_err();
        rng.fill_bytes(&mut offer_nonce);
        rng.fill_bytes(&mut moq_auth_token);

        let terminated = Arc::new(AtomicBool::new(false));
        let snapshot = {
            let mut active = self.active_call.lock().expect("active call mutex");
            if active.is_some() {
                return Err(CoreError::InvalidState("a call is already active".into()));
            }
            let ctx = ActiveCallContext {
                call_id: call_id.clone(),
                peer_id: contact.peer_id.clone(),
                peer_alias: contact.alias.clone(),
                peer_identity_key: contact.identity_key.clone(),
                peer_endpoint_id: contact.iroh_endpoint_id,
                outgoing: true,
                with_video,
                phase: CallPhase::Dialing,
                audio_muted: false,
                video_enabled: with_video,
                remote_audio_muted: false,
                remote_video_enabled: with_video,
                trust_state: contact.trust_state,
                tx_key_id: 1,
                tx_secret: tx_secret.clone(),
                rx_key_id: 1,
                rx_secret: None,
                offer_nonce,
                moq_auth_token: moq_auth_token.clone(),
                control_conn: None,
                media_session: None,
                terminated: terminated.clone(),
                started_at: Instant::now(),
                started_at_ms: now_ms(),
            };
            let snap = ctx.snapshot(None);
            *active = Some(ctx);
            snap
        };
        *self.active_terminated.write().expect("term rwlock") = Some(terminated);
        self.emit_sink().on_call_state_changed(snapshot);

        let offer = ControlMessage {
            message_id: Uuid::new_v4().to_string(),
            payload: Some(Payload::CallOffer(CallOffer {
                call_id: call_id.clone(),
                with_video,
                sframe_tx_key: tx_secret.as_bytes().to_vec(),
                sframe_key_id: 1,
                caller_iroh_endpoint_id: self.endpoint.id().as_bytes().to_vec(),
                channel_binding_nonce: offer_nonce.to_vec(),
                moq_auth_token,
                codec_caps: vec!["opus".into(), "h264".into()],
            })),
        };
        let envelope = self.encrypt_control_message(&contact, &offer)?;

        // Best-effort serverless wake-up ring over any user-configured Nostr / WS signaling relays
        self.publish_serverless_ring(&contact, &envelope);

        // Dial peer directly over Iroh `/scytale/ctrl/1`
        let peer_addr = self.resolve_peer_addr(&contact)?;
        let conn = dial_control_peer(&self.endpoint, peer_addr).await?;
        send_wire_envelope(&conn, &envelope).await?;

        {
            let mut active = self.active_call.lock().expect("active call mutex");
            if let Some(ctx) = active.as_mut()
                && ctx.call_id == call_id
            {
                ctx.control_conn = Some(conn.clone());
            }
        }

        // Spawn reader loop for peer's encrypted `CallAnswer`, `CallMediaKeyRotate`, `CallHangup`
        let core_clone = Arc::clone(self);
        tokio::spawn(async move {
            core_clone.drive_control_connection(conn).await;
        });

        Ok(call_id)
    }

    /// Accepts an incoming Signal-authenticated call, computes the QUIC↔Signal channel-binding MAC,
    /// sends `CallAnswer` over `libsignal`, and readies `moq-lite-07` media acceptance.
    pub async fn accept_call(
        self: &Arc<Self>,
        call_id: &str,
        with_video: bool,
    ) -> CoreResult<()> {
        let (contact, conn, tx_secret, offer_nonce, peer_ep_id) = {
            let mut active = self.active_call.lock().expect("active call mutex");
            let ctx = active
                .as_mut()
                .filter(|c| c.call_id == call_id && c.phase == CallPhase::Ringing)
                .ok_or_else(|| CoreError::InvalidState("no matching ringing call".into()))?;
            ctx.phase = CallPhase::ConnectingMedia;
            ctx.with_video = with_video;
            ctx.video_enabled = with_video;
            let contact = self
                .vault
                .get_contact(&ctx.peer_id)?
                .ok_or_else(|| CoreError::ContactNotFound(ctx.peer_id.clone()))?;
            let conn = ctx
                .control_conn
                .clone()
                .ok_or_else(|| CoreError::InvalidState("missing control connection".into()))?;
            let snap = ctx.snapshot(None);
            let res = (
                contact,
                conn,
                ctx.tx_secret.clone(),
                ctx.offer_nonce,
                ctx.peer_endpoint_id,
            );
            self.emit_sink().on_call_state_changed(snap);
            res
        };

        let mut answer_nonce = [0u8; 32];
        OsRng.unwrap_err().fill_bytes(&mut answer_nonce);
        let binding_mac = compute_channel_binding_mac(
            &tx_secret,
            call_id,
            self.endpoint.id().as_bytes(),
            &peer_ep_id,
            &offer_nonce,
            &answer_nonce,
        )?;

        let answer = ControlMessage {
            message_id: Uuid::new_v4().to_string(),
            payload: Some(Payload::CallAnswer(CallAnswer {
                call_id: call_id.to_string(),
                accepted: true,
                with_video,
                sframe_tx_key: tx_secret.as_bytes().to_vec(),
                sframe_key_id: 1,
                callee_iroh_endpoint_id: self.endpoint.id().as_bytes().to_vec(),
                channel_binding_nonce: answer_nonce.to_vec(),
                channel_binding_mac: binding_mac.to_vec(),
            })),
        };
        let env = self.encrypt_control_message(&contact, &answer)?;
        send_wire_envelope(&conn, &env).await?;
        Ok(())
    }

    /// Declines an incoming ringing call cleanly.
    pub async fn decline_call(self: &Arc<Self>, call_id: &str) -> CoreResult<()> {
        let info = {
            let active = self.active_call.lock().expect("active call mutex");
            active.as_ref().filter(|c| c.call_id == call_id).map(|c| {
                (c.peer_id.clone(), c.control_conn.clone())
            })
        };
        self.hangup_call_immediate(call_id);
        if let Some((peer_id, Some(conn))) = info
            && let Ok(Some(contact)) = self.vault.get_contact(&peer_id)
        {
            let msg = ControlMessage {
                message_id: Uuid::new_v4().to_string(),
                payload: Some(Payload::CallHangup(CallHangup {
                    call_id: call_id.to_string(),
                    reason: HangupReason::Declined as i32,
                })),
            };
            if let Ok(env) = self.encrypt_control_message(&contact, &msg) {
                let _ = tokio::time::timeout(
                    Duration::from_secs(2),
                    send_wire_envelope(&conn, &env),
                )
                .await;
            }
        }
        Ok(())
    }

    /// **CVE-2026-113380 Hardened Immediate Hangup**:
    /// Lock-free atomic teardown that flips `terminated = true` immediately (halting local
    /// SFrame encryption and MoQ media streams BEFORE touching any async network/FSM queue),
    /// then sends a best-effort encrypted `CallHangup` with a hard 3-second cutoff.
    pub fn hangup_call_immediate(self: &Arc<Self>, call_id: &str) {
        // 1. Out-of-band lock-free termination flag FIRST
        if let Ok(guard) = self.active_terminated.read()
            && let Some(flag) = guard.as_ref()
        {
            flag.store(true, Ordering::Release);
        }

        // 2. Detach active call and kill media session immediately
        let detached = {
            let mut active = self.active_call.lock().expect("active call mutex");
            if active.as_ref().is_some_and(|c| c.call_id == call_id || call_id.is_empty()) {
                active.take()
            } else {
                None
            }
        };

        if let Some(mut ctx) = detached {
            ctx.force_terminate_local();
            ctx.phase = CallPhase::Idle;
            let duration_secs = ctx.started_at.elapsed().as_secs();
            let _ = self.vault.record_call_log(&CallLogRecord {
                call_id: ctx.call_id.clone(),
                peer_id: ctx.peer_id.clone(),
                outgoing: ctx.outgoing,
                with_video: ctx.with_video,
                started_at_ms: ctx.started_at_ms,
                duration_secs,
                outcome: "ended".into(),
            });
            self.emit_sink()
                .on_call_state_changed(ctx.snapshot(Some("Local hangup".into())));

            if let Some(conn) = ctx.control_conn.take() {
                let core_clone = Arc::clone(self);
                let peer_id = ctx.peer_id;
                let cid = ctx.call_id;
                tokio::spawn(async move {
                    let _ = tokio::time::timeout(Duration::from_secs(3), async {
                        if let Ok(Some(contact)) = core_clone.vault.get_contact(&peer_id) {
                            let msg = ControlMessage {
                                message_id: Uuid::new_v4().to_string(),
                                payload: Some(Payload::CallHangup(CallHangup {
                                    call_id: cid,
                                    reason: HangupReason::Normal as i32,
                                })),
                            };
                            if let Ok(env) = core_clone.encrypt_control_message(&contact, &msg) {
                                let _ = send_wire_envelope(&conn, &env).await;
                                // Allow QUIC packet transmission of the encrypted CallHangup
                                // before sending CONNECTION_CLOSE (local media is already stopped).
                                tokio::time::sleep(Duration::from_millis(120)).await;
                            }
                        }
                        conn.close(0u32.into(), b"hangup");
                    })
                    .await;
                });
            }
        }
    }

    pub fn is_call_terminated(&self) -> bool {
        self.active_terminated
            .read()
            .expect("term rwlock")
            .as_ref()
            .is_some_and(|f| f.load(Ordering::Acquire))
    }

    pub fn set_audio_muted(&self, muted: bool) {
        let mut active = self.active_call.lock().expect("active call mutex");
        if let Some(ctx) = active.as_mut() {
            ctx.audio_muted = muted;
            if let Some(media) = &ctx.media_session {
                media.set_audio_muted(muted);
            }
            self.emit_sink().on_call_state_changed(ctx.snapshot(None));
        }
    }

    pub fn set_video_enabled(&self, enabled: bool) {
        let mut active = self.active_call.lock().expect("active call mutex");
        if let Some(ctx) = active.as_mut() {
            ctx.video_enabled = enabled;
            if let Some(media) = &ctx.media_session {
                media.set_video_enabled(enabled);
            }
            self.emit_sink().on_call_state_changed(ctx.snapshot(None));
        }
    }

    /// Encrypts and transmits one encoded Opus audio frame over the active MoQ media session.
    pub fn send_audio_frame(&self, opus_bytes: &[u8], timestamp_ms: u64) -> CoreResult<()> {
        let media = {
            let active = self.active_call.lock().expect("active call mutex");
            active.as_ref().and_then(|c| c.media_session.clone())
        };
        if let Some(media) = media {
            media.send_audio_frame(opus_bytes, timestamp_ms)?;
        }
        Ok(())
    }

    /// Encrypts and transmits one encoded H.264 video frame over the active MoQ media session.
    pub fn send_video_frame(
        &self,
        h264_bytes: &[u8],
        timestamp_ms: u64,
        is_keyframe: bool,
    ) -> CoreResult<()> {
        let media = {
            let active = self.active_call.lock().expect("active call mutex");
            active.as_ref().and_then(|c| c.media_session.clone())
        };
        if let Some(media) = media {
            media.send_video_frame(h264_bytes, timestamp_ms, is_keyframe)?;
        }
        Ok(())
    }

    /// Rotates the active call's outgoing SFrame media key and distributes the new 32-byte key
    /// inside the `libsignal` Double Ratchet control channel.
    pub async fn rotate_media_keys(&self) -> CoreResult<u64> {
        let new_secret = CallMediaSecret::generate();
        let (call_id, new_key_id, peer_id, conn, media) = {
            let mut active = self.active_call.lock().expect("active call mutex");
            let ctx = active
                .as_mut()
                .filter(|c| c.phase == CallPhase::Active)
                .ok_or_else(|| CoreError::InvalidState("no active call to rekey".into()))?;
            ctx.tx_key_id += 1;
            ctx.tx_secret = new_secret.clone();
            let conn = ctx
                .control_conn
                .clone()
                .ok_or_else(|| CoreError::InvalidState("missing control connection".into()))?;
            (
                ctx.call_id.clone(),
                ctx.tx_key_id,
                ctx.peer_id.clone(),
                conn,
                ctx.media_session.clone(),
            )
        };

        let contact = self
            .vault
            .get_contact(&peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id))?;

        let msg = ControlMessage {
            message_id: Uuid::new_v4().to_string(),
            payload: Some(Payload::MediaKeyRotate(CallMediaKeyRotate {
                call_id,
                new_key_id,
                new_sframe_tx_key: new_secret.as_bytes().to_vec(),
            })),
        };
        let env = self.encrypt_control_message(&contact, &msg)?;
        send_wire_envelope(&conn, &env).await?;

        if let Some(media) = media {
            media.rotate_tx_key(new_key_id, &new_secret)?;
        }
        Ok(new_key_id)
    }

    pub fn current_metrics(&self) -> Option<CallNetworkMetrics> {
        let active = self.active_call.lock().expect("active call mutex");
        let ctx = active.as_ref()?;
        let media_stats = ctx
            .media_session
            .as_ref()
            .map(|m| m.stats())
            .unwrap_or_default();
        let path = match self.get_active_network_profile().iroh_relay_policy {
            IrohRelayPolicy::Disabled => "Direct (Zero-Relay P2P)".to_string(),
            _ if self.get_active_network_profile().force_relay_only => "Relayed (Privacy Mode)".to_string(),
            _ => "P2P QUIC (Hole-Punch / Relay Fallback)".to_string(),
        };
        Some(CallNetworkMetrics {
            call_id: ctx.call_id.clone(),
            transport_path: path,
            sframe_tx_key_id: ctx.tx_key_id,
            media_stats,
        })
    }

    pub async fn shutdown(&self) {
        self.shutdown.cancel();
        if let Ok(guard) = self.active_terminated.read()
            && let Some(flag) = guard.as_ref()
        {
            flag.store(true, Ordering::Release);
        }
        if let Ok(mut active) = self.active_call.lock()
            && let Some(ctx) = active.take()
        {
            ctx.force_terminate_local();
        }
        self.endpoint.close().await;
    }

    // ---- Internal Accept Loop & Signal Processing ----

    fn spawn_accept_loop(self: &Arc<Self>) {
        let core = Arc::clone(self);
        tokio::spawn(async move {
            loop {
                let incoming = tokio::select! {
                    _ = core.shutdown.cancelled() => break,
                    inc = core.endpoint.accept() => match inc {
                        Some(inc) => inc,
                        None => break,
                    }
                };

                let core_conn = Arc::clone(&core);
                tokio::spawn(async move {
                    let conn = match incoming.await {
                        Ok(c) => c,
                        Err(e) => {
                            debug!("incoming iroh handshake failed: {e}");
                            return;
                        }
                    };
                    let alpn = conn.alpn();
                    if alpn == CONTROL_ALPN {
                        core_conn.drive_control_connection(conn).await;
                    } else if alpn == MOQ_MEDIA_ALPN {
                        core_conn.handle_incoming_moq_connection(conn).await;
                    } else {
                        debug!("closing unknown ALPN connection");
                        conn.close(1u32.into(), b"unknown-alpn");
                    }
                });
            }
        });
    }

    async fn drive_control_connection(self: &Arc<Self>, conn: Connection) {
        let remote_ep = conn.remote_id();
        let remote_ep_bytes = *remote_ep.as_bytes();
        loop {
            let env = tokio::select! {
                _ = self.shutdown.cancelled() => break,
                res = recv_wire_envelope(&conn) => match res {
                    Ok(env) => env,
                    Err(e) => {
                        debug!("control stream closed from {remote_ep}: {e}");
                        break;
                    }
                }
            };

            if let Err(e) = self.handle_wire_envelope(&conn, remote_ep_bytes, env).await {
                warn!("failed processing wire envelope from {remote_ep}: {e}");
            }
        }

        // If the remote control connection closed while a call with this peer is still active,
        // terminate local media immediately so hardware never lingers on peer disconnect.
        let orphaned = {
            let mut active = self.active_call.lock().expect("active call mutex");
            if active
                .as_ref()
                .is_some_and(|c| c.peer_endpoint_id == remote_ep_bytes)
            {
                active.take()
            } else {
                None
            }
        };
        if let Some(mut ctx) = orphaned {
            ctx.force_terminate_local();
            ctx.phase = CallPhase::Idle;
            self.emit_sink()
                .on_call_state_changed(ctx.snapshot(Some("Peer disconnected".into())));
        }
    }

    async fn handle_wire_envelope(
        self: &Arc<Self>,
        conn: &Connection,
        remote_ep_bytes: [u8; 32],
        env: WireEnvelope,
    ) -> CoreResult<()> {
        let msg = self.decrypt_control_message(&env)?;
        let Some(payload) = msg.payload else {
            return Ok(());
        };

        match payload {
            Payload::CallOffer(offer) => {
                self.handle_incoming_offer(conn.clone(), remote_ep_bytes, &env.sender_identity_key, offer)
                    .await?;
            }
            Payload::CallAnswer(answer) => {
                self.handle_incoming_answer(remote_ep_bytes, answer).await?;
            }
            Payload::MediaKeyRotate(rot) => {
                let new_secret = CallMediaSecret::from_slice(&rot.new_sframe_tx_key)?;
                let media = {
                    let mut active = self.active_call.lock().expect("active call mutex");
                    if let Some(ctx) = active.as_mut()
                        && ctx.call_id == rot.call_id
                    {
                        ctx.rx_key_id = rot.new_key_id;
                        ctx.rx_secret = Some(new_secret.clone());
                        ctx.media_session.clone()
                    } else {
                        None
                    }
                };
                if let Some(media) = media {
                    media.install_rx_key(rot.new_key_id, &new_secret)?;
                }
            }
            Payload::StateUpdate(CallStateUpdate {
                call_id,
                audio_muted,
                video_enabled,
            }) => {
                let mut active = self.active_call.lock().expect("active call mutex");
                if let Some(ctx) = active.as_mut()
                    && ctx.call_id == call_id
                {
                    ctx.remote_audio_muted = audio_muted;
                    ctx.remote_video_enabled = video_enabled;
                    self.emit_sink().on_call_state_changed(ctx.snapshot(None));
                }
            }
            Payload::CallHangup(hangup) => {
                let detached = {
                    let mut active = self.active_call.lock().expect("active call mutex");
                    if active.as_ref().is_some_and(|c| c.call_id == hangup.call_id) {
                        active.take()
                    } else {
                        None
                    }
                };
                if let Some(mut ctx) = detached {
                    ctx.force_terminate_local();
                    ctx.phase = CallPhase::Idle;
                    self.emit_sink()
                        .on_call_state_changed(ctx.snapshot(Some("Remote hangup".into())));
                }
            }
            Payload::PrekeyReplenish(_) | Payload::ChatEnvelope(_) => {
                debug!("received non-call control payload (reserved/replenish)");
            }
        }
        Ok(())
    }

    async fn handle_incoming_offer(
        self: &Arc<Self>,
        conn: Connection,
        remote_ep_bytes: [u8; 32],
        sender_identity_bytes: &[u8],
        offer: CallOffer,
    ) -> CoreResult<()> {
        // Verify Iroh EndpointId matches the signed Signal offer payload!
        if offer.caller_iroh_endpoint_id.as_slice() != remote_ep_bytes.as_slice() {
            return Err(CoreError::ChannelBindingFailed(offer.call_id));
        }
        let sender_key = IdentityKey::decode(sender_identity_bytes)?;
        let peer_id = peer_id_from_identity_key(&sender_key);
        let contact = self
            .vault
            .get_contact(&peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.clone()))?;

        if contact.iroh_endpoint_id != remote_ep_bytes {
            return Err(CoreError::ChannelBindingFailed(offer.call_id));
        }

        let rx_secret = CallMediaSecret::from_slice(&offer.sframe_tx_key)?;
        let mut offer_nonce = [0u8; 32];
        if offer.channel_binding_nonce.len() != 32 {
            return Err(CoreError::ChannelBindingFailed(offer.call_id));
        }
        offer_nonce.copy_from_slice(&offer.channel_binding_nonce);

        let local_tx_secret = CallMediaSecret::generate();
        let terminated = Arc::new(AtomicBool::new(false));
        let local_id = self.local_device()?.identity_public_key;

        let (snap, incoming_info) = {
            let mut active = self.active_call.lock().expect("active call mutex");
            if let Some(existing) = active.as_ref() {
                if existing.peer_id == peer_id
                    && existing.phase == CallPhase::Dialing
                    && ActiveCallContext::local_wins_glare(&local_id, sender_identity_bytes)
                {
                    // Local wins glare tie-break: ignore remote duplicate offer
                    return Ok(());
                } else if existing.phase != CallPhase::Idle {
                    // Busy with another call
                    return Ok(());
                }
            }

            let ctx = ActiveCallContext {
                call_id: offer.call_id.clone(),
                peer_id: contact.peer_id.clone(),
                peer_alias: contact.alias.clone(),
                peer_identity_key: contact.identity_key.clone(),
                peer_endpoint_id: remote_ep_bytes,
                outgoing: false,
                with_video: offer.with_video,
                phase: CallPhase::Ringing,
                audio_muted: false,
                video_enabled: offer.with_video,
                remote_audio_muted: false,
                remote_video_enabled: offer.with_video,
                trust_state: contact.trust_state,
                tx_key_id: 1,
                tx_secret: local_tx_secret,
                rx_key_id: offer.sframe_key_id,
                rx_secret: Some(rx_secret),
                offer_nonce,
                moq_auth_token: offer.moq_auth_token,
                control_conn: Some(conn),
                media_session: None,
                terminated: terminated.clone(),
                started_at: Instant::now(),
                started_at_ms: now_ms(),
            };
            let snap = ctx.snapshot(None);
            let incoming_info = IncomingCallOffer {
                call_id: ctx.call_id.clone(),
                peer_id: ctx.peer_id.clone(),
                peer_alias: ctx.peer_alias.clone(),
                with_video: ctx.with_video,
                trust_state: ctx.trust_state,
            };
            *active = Some(ctx);
            (snap, incoming_info)
        };

        *self.active_terminated.write().expect("term rwlock") = Some(terminated);
        let sink = self.emit_sink();
        sink.on_call_state_changed(snap);
        sink.on_incoming_call(incoming_info);
        Ok(())
    }

    async fn handle_incoming_answer(
        self: &Arc<Self>,
        remote_ep_bytes: [u8; 32],
        answer: CallAnswer,
    ) -> CoreResult<()> {
        if !answer.accepted {
            self.hangup_call_immediate(&answer.call_id);
            return Ok(());
        }
        let rx_secret = CallMediaSecret::from_slice(&answer.sframe_tx_key)?;

        let (
            call_id,
            peer_id,
            peer_ep_id,
            peer_id_key,
            moq_token,
            tx_key_id,
            tx_secret,
            with_video,
            terminated,
        ) = {
            let mut active = self.active_call.lock().expect("active call mutex");
            let ctx = active
                .as_mut()
                .filter(|c| c.call_id == answer.call_id && c.outgoing)
                .ok_or_else(|| CoreError::InvalidState("unexpected CallAnswer".into()))?;

            if answer.callee_iroh_endpoint_id.as_slice() != remote_ep_bytes.as_slice()
                || ctx.peer_endpoint_id != remote_ep_bytes
            {
                return Err(CoreError::ChannelBindingFailed(answer.call_id));
            }

            // Verify QUIC↔Signal channel binding MAC inside libsignal-authenticated CallAnswer
            verify_channel_binding_mac(
                &rx_secret,
                &ctx.call_id,
                self.endpoint.id().as_bytes(),
                &remote_ep_bytes,
                &ctx.offer_nonce,
                &answer.channel_binding_nonce,
                &answer.channel_binding_mac,
            )?;

            ctx.phase = CallPhase::ConnectingMedia;
            ctx.rx_key_id = answer.sframe_key_id;
            ctx.rx_secret = Some(rx_secret.clone());
            ctx.remote_video_enabled = answer.with_video;
            self.emit_sink().on_call_state_changed(ctx.snapshot(None));

            (
                ctx.call_id.clone(),
                ctx.peer_id.clone(),
                ctx.peer_endpoint_id,
                ctx.peer_identity_key.clone(),
                ctx.moq_auth_token.clone(),
                ctx.tx_key_id,
                ctx.tx_secret.clone(),
                ctx.with_video,
                ctx.terminated.clone(),
            )
        };

        let contact = self
            .vault
            .get_contact(&peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id))?;
        let peer_addr = self.resolve_peer_addr(&contact)?;
        let local_id_key = self.local_device()?.identity_public_key;

        let (media_sess, mut frame_rx) = EncryptedMoqSession::connect_caller(
            &self.endpoint,
            peer_addr,
            call_id.clone(),
            moq_token,
            local_id_key,
            peer_id_key,
            tx_key_id,
            &tx_secret,
            answer.sframe_key_id,
            &rx_secret,
            with_video,
            terminated,
        )
        .await?;

        {
            let mut active = self.active_call.lock().expect("active call mutex");
            if let Some(ctx) = active.as_mut()
                && ctx.call_id == call_id
                && ctx.peer_endpoint_id == peer_ep_id
            {
                ctx.media_session = Some(media_sess);
                ctx.phase = CallPhase::Active;
                self.emit_sink().on_call_state_changed(ctx.snapshot(None));
            }
        }

        let core_clone = Arc::clone(self);
        tokio::spawn(async move {
            while let Some(frame) = frame_rx.recv().await {
                core_clone
                    .emit_sink()
                    .on_decrypted_media_frame(call_id.clone(), frame);
            }
        });

        Ok(())
    }

    async fn handle_incoming_moq_connection(self: &Arc<Self>, conn: Connection) {
        let remote_ep = *conn.remote_id().as_bytes();
        let params = {
            let active = self.active_call.lock().expect("active call mutex");
            active.as_ref().and_then(|ctx| {
                if ctx.peer_endpoint_id != remote_ep {
                    return None;
                }
                let rx_secret = ctx.rx_secret.clone()?;
                Some((
                    ctx.call_id.clone(),
                    ctx.moq_auth_token.clone(),
                    ctx.peer_identity_key.clone(),
                    ctx.tx_key_id,
                    ctx.tx_secret.clone(),
                    ctx.rx_key_id,
                    rx_secret,
                    ctx.with_video,
                    ctx.terminated.clone(),
                ))
            })
        };

        let Some((
            call_id,
            expected_token,
            remote_id_key,
            tx_key_id,
            tx_secret,
            rx_key_id,
            rx_secret,
            with_video,
            terminated,
        )) = params
        else {
            warn!("rejecting unsolicited MoQ connection");
            conn.close(2u32.into(), b"no-active-call");
            return;
        };

        let Ok(local_dev) = self.local_device() else {
            return;
        };

        match EncryptedMoqSession::accept_callee(
            conn,
            call_id.clone(),
            &expected_token,
            local_dev.identity_public_key,
            remote_id_key,
            tx_key_id,
            &tx_secret,
            rx_key_id,
            &rx_secret,
            with_video,
            terminated,
        )
        .await
        {
            Ok((media_sess, mut frame_rx)) => {
                {
                    let mut active = self.active_call.lock().expect("active call mutex");
                    if let Some(ctx) = active.as_mut()
                        && ctx.call_id == call_id
                    {
                        ctx.media_session = Some(media_sess);
                        ctx.phase = CallPhase::Active;
                        self.emit_sink().on_call_state_changed(ctx.snapshot(None));
                    }
                }
                let core_clone = Arc::clone(self);
                tokio::spawn(async move {
                    while let Some(frame) = frame_rx.recv().await {
                        core_clone
                            .emit_sink()
                            .on_decrypted_media_frame(call_id.clone(), frame);
                    }
                });
            }
            Err(e) => {
                warn!("failed to accept MoQ media session for {call_id}: {e}");
            }
        }
    }

    fn encrypt_control_message(
        &self,
        contact: &ContactRecord,
        msg: &ControlMessage,
    ) -> CoreResult<WireEnvelope> {
        let _guard = self.signal_lock.lock().expect("signal mutex");
        let local_pair = self.vault.load_identity_key_pair()?;
        let local_addr =
            protocol_address_for_identity(local_pair.identity_key(), DEFAULT_DEVICE_ID)?;
        let remote_key = IdentityKey::decode(&contact.identity_key)?;
        let remote_addr = protocol_address_for_identity(&remote_key, contact.device_id)?;

        let mut stores = self.vault.signal_stores();
        let mut rng = OsRng.unwrap_err();
        let plaintext = msg.encode_to_vec();
        let ct = message_encrypt(
            &plaintext,
            &remote_addr,
            &local_addr,
            &mut stores.session,
            &mut stores.identity,
            SystemTime::now(),
            &mut rng,
        )
        .now_or_never()
        .expect("SQLCipher Signal store resolves synchronously")?;

        let kind = match ct.message_type() {
            CiphertextMessageType::PreKey => CiphertextKind::Prekey,
            _ => CiphertextKind::Whisper,
        };

        Ok(WireEnvelope {
            version: 1,
            sender_identity_key: local_pair.identity_key().serialize().to_vec(),
            sender_device_id: DEFAULT_DEVICE_ID,
            ciphertext_kind: kind as i32,
            signal_ciphertext: ct.serialize().to_vec(),
            sent_at_ms: now_ms() as u64,
        })
    }

    fn decrypt_control_message(&self, env: &WireEnvelope) -> CoreResult<ControlMessage> {
        let _guard = self.signal_lock.lock().expect("signal mutex");
        let local_pair = self.vault.load_identity_key_pair()?;
        let local_addr =
            protocol_address_for_identity(local_pair.identity_key(), DEFAULT_DEVICE_ID)?;
        let sender_key = IdentityKey::decode(&env.sender_identity_key)?;
        let sender_addr = protocol_address_for_identity(&sender_key, env.sender_device_id)?;

        let ciphertext = match CiphertextKind::try_from(env.ciphertext_kind) {
            Ok(CiphertextKind::Prekey) => CiphertextMessage::PreKeySignalMessage(
                PreKeySignalMessage::try_from(env.signal_ciphertext.as_slice())?,
            ),
            _ => CiphertextMessage::SignalMessage(SignalMessage::try_from(
                env.signal_ciphertext.as_slice(),
            )?),
        };

        let mut stores = self.vault.signal_stores();
        let mut rng = OsRng.unwrap_err();
        let plaintext = match message_decrypt(
            &ciphertext,
            &sender_addr,
            &local_addr,
            &mut stores.session,
            &mut stores.identity,
            &mut stores.pre_key,
            &stores.signed_pre_key,
            &mut stores.kyber_pre_key,
            &mut rng,
        )
        .now_or_never()
        .expect("SQLCipher Signal store resolves synchronously")
        {
            Ok(pt) => pt,
            Err(SignalProtocolError::UntrustedIdentity(_)) => {
                let peer_id = peer_id_from_identity_key(&sender_key);
                let _ = self
                    .vault
                    .set_contact_trust_state(&peer_id, TrustState::IdentityChanged, None);
                if let Ok(sn) = compute_safety_number(local_pair.identity_key(), &sender_key) {
                    self.emit_sink()
                        .on_identity_key_changed(peer_id.clone(), sn.formatted);
                }
                return Err(CoreError::UntrustedIdentity { peer_id });
            }
            Err(e) => return Err(CoreError::Signal(e)),
        };

        ControlMessage::decode(plaintext.as_slice())
            .map_err(|e| CoreError::Signaling(scytale_signaling::SignalingError::Protobuf(e.to_string())))
    }

    fn resolve_peer_addr(&self, contact: &ContactRecord) -> CoreResult<EndpointAddr> {
        if let Some(hint) = self
            .peer_addr_hints
            .read()
            .expect("hints rwlock")
            .get(&contact.peer_id)
        {
            return Ok(hint.clone());
        }
        let ep_id = endpoint_id_from_bytes(&contact.iroh_endpoint_id)?;
        Ok(EndpointAddr::from(ep_id))
    }

    fn publish_serverless_ring(&self, contact: &ContactRecord, envelope: &WireEnvelope) {
        let profile = self.get_active_network_profile();
        let providers = build_signaling_providers(&profile.signaling_endpoints);
        if providers.is_empty() {
            return;
        }
        let now_secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let Ok(tag) = derive_blinded_ring_tag(&contact.pair_tag_secret, now_secs) else {
            return;
        };
        let env = envelope.clone();
        tokio::spawn(async move {
            for provider in providers {
                if let Err(e) = provider.publish_envelope(&tag, &env).await {
                    debug!("serverless ring publish to {} failed: {e}", provider.url());
                } else {
                    info!("published blinded ring envelope to {}", provider.url());
                }
            }
        });
    }
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}
