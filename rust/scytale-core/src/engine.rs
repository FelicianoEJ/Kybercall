use std::collections::HashMap;
use std::path::Path;
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use futures_util::{FutureExt, StreamExt};
use iroh::endpoint::Connection;
use iroh::{Endpoint, EndpointAddr, RelayUrl, Watcher};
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
    CallAnswer, CallHangup, CallMediaKeyRotate, CallOffer, CallStateUpdate, ChatEnvelope,
    CiphertextKind, ControlMessage, HangupReason, WireEnvelope, control_message::Payload,
};
use scytale_signaling::{
    CONTROL_ALPN, EndpointProbeResult, RelayConnectionStatus, build_iroh_endpoint,
    build_signaling_providers, default_relay_urls, dial_control_peer, endpoint_id_from_bytes,
    export_contact_card_uri, hot_reload_network_profile, parse_contact_card_uri,
    probe_endpoint_url, probe_endpoint_url_with_options, recv_wire_envelope, send_wire_envelope,
    snapshot_relay_statuses,
};
use scytale_storage::{
    CallLogRecord, ChatAttachmentRecord, ChatDeliveryState, ChatMessageRecord, ChatThreadSummary,
    ContactRecord, HttpHeaderEntry, IrohRelayPolicy, LocalDeviceRecord, NetworkProfile,
    RelayAuthMode, ScytaleVault, SignalingBackendKind, TrustState,
};
use tokio_util::sync::CancellationToken;
use tracing::{debug, info, warn};
use uuid::Uuid;

use crate::call_fsm::ActiveCallContext;
use crate::error::{CoreError, CoreResult};
use crate::events::{
    CallNetworkMetrics, CallPhase, CoreEventSink, IncomingCallOffer, NoopEventSink,
};

/// Maximum Signal-encrypted attachment size per chat message (8 MiB).
pub const MAX_CHAT_ATTACHMENT_BYTES: usize = 8 * 1024 * 1024;

/// Cross-platform Scytale core engine owning the encrypted SQLCipher vault,
/// `libsignal` sessions, live Iroh QUIC endpoint, runtime-reconfigurable network profiles,
/// hardened Call FSM, E2EE P2P chat, and SFrame-encrypted `moq-lite-07` media sessions.
pub struct ScytaleCore {
    vault: ScytaleVault,
    endpoint: Endpoint,
    iroh_secret_key: [u8; 32],
    active_profile: RwLock<NetworkProfile>,
    active_call: Mutex<Option<ActiveCallContext>>,
    /// Dedicated lock-free termination slot mirroring the active call's `AtomicBool`
    /// so `hangup_call_immediate` NEVER contends on async locks or FSM queues.
    active_terminated: RwLock<Option<Arc<AtomicBool>>>,
    /// Reusable live `/scytale/ctrl/1` connections for instant E2EE chat delivery & receipts.
    peer_chat_conns: RwLock<HashMap<String, Connection>>,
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

        info!(
            "ScytaleCore initialized endpoint={} profile={} mdns={} public_dns={}",
            endpoint.id(),
            profile.name,
            profile.discovery.enable_mdns,
            profile.discovery.enable_public_dns_lookup
        );

        let core = Arc::new(Self {
            vault,
            endpoint,
            iroh_secret_key: local.iroh_secret_key,
            active_profile: RwLock::new(profile),
            active_call: Mutex::new(None),
            active_terminated: RwLock::new(None),
            peer_chat_conns: RwLock::new(HashMap::new()),
            peer_addr_hints: RwLock::new(HashMap::new()),
            signal_lock: Mutex::new(()),
            sink: RwLock::new(Arc::new(NoopEventSink)),
            shutdown: CancellationToken::new(),
        });

        core.spawn_accept_loop();
        core.spawn_relay_status_watcher();
        Ok(core)
    }

    fn spawn_relay_status_watcher(self: &Arc<Self>) {
        let endpoint = self.endpoint.clone();
        let shutdown = self.shutdown.clone();
        tokio::spawn(async move {
            let mut stream = endpoint.home_relay_status().stream();
            loop {
                tokio::select! {
                    _ = shutdown.cancelled() => break,
                    maybe_statuses = stream.next() => {
                        let Some(statuses) = maybe_statuses else { break };
                        for st in statuses {
                            if let Some(reason) = st.auth_denied_reason() {
                                warn!(
                                    "iroh relay {} authentication denied: {reason}",
                                    st.url()
                                );
                            } else if st.is_protocol_incompatible() {
                                warn!("iroh relay {} protocol incompatible", st.url());
                            } else if st.is_connected() {
                                info!("iroh home relay connected: {}", st.url());
                            } else if let Some(err) = st.last_error() {
                                warn!("iroh relay {} error: {err:#}", st.url());
                            }
                        }
                    }
                }
            }
        });
    }

    pub fn set_event_sink(&self, sink: Arc<dyn CoreEventSink>) {
        crate::logging::set_global_log_sink(sink.clone());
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

    /// Returns the live connection and authentication status of every active Iroh home relay.
    pub fn list_relay_statuses(&self) -> Vec<RelayConnectionStatus> {
        snapshot_relay_statuses(&self.endpoint)
    }

    /// Saves a user-configured `NetworkProfile` into SQLCipher and hot-reloads Iroh relays
    /// (including auth keys/tokens) and discovery services immediately if `make_active` is true.
    pub async fn save_and_apply_network_profile(
        &self,
        profile: NetworkProfile,
        make_active: bool,
    ) -> CoreResult<()> {
        profile.validate()?;
        if make_active {
            let prev = self.get_active_network_profile();
            // Validate & apply live (including Iroh Services API key parsing) BEFORE persisting
            // so malformed API keys report immediately instead of saving broken state.
            hot_reload_network_profile(&self.endpoint, self.iroh_secret_key, &prev, &profile)
                .await?;
            self.vault
                .save_network_profile(&profile, true, now_ms())?;
            *self.active_profile.write().expect("profile rwlock") = profile;
        } else {
            self.vault
                .save_network_profile(&profile, false, now_ms())?;
        }
        Ok(())
    }

    pub async fn activate_network_profile(&self, profile_id: &str) -> CoreResult<NetworkProfile> {
        let prev = self.get_active_network_profile();
        let next = self.vault.set_active_network_profile(profile_id)?;
        hot_reload_network_profile(&self.endpoint, self.iroh_secret_key, &prev, &next).await?;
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
        self.export_network_profile_uri_with_options(profile_id, true)
    }

    pub fn export_network_profile_uri_with_options(
        &self,
        profile_id: &str,
        include_secrets: bool,
    ) -> CoreResult<String> {
        let profiles = self.vault.list_network_profiles()?;
        let found = profiles
            .into_iter()
            .find(|(p, _)| p.id == profile_id)
            .map(|(p, _)| p)
            .ok_or_else(|| CoreError::InvalidState(format!("profile '{profile_id}' not found")))?;
        Ok(found.to_share_uri_with_options(include_secrets)?)
    }

    pub async fn probe_endpoint(
        &self,
        url: &str,
        kind: Option<SignalingBackendKind>,
    ) -> EndpointProbeResult {
        probe_endpoint_url(url, kind, Duration::from_secs(5)).await
    }

    pub async fn probe_endpoint_with_options(
        &self,
        url: &str,
        kind: Option<SignalingBackendKind>,
        auth_mode: Option<RelayAuthMode>,
        auth_secret: Option<&str>,
        custom_headers: &[HttpHeaderEntry],
    ) -> EndpointProbeResult {
        probe_endpoint_url_with_options(
            url,
            kind,
            auth_mode,
            auth_secret,
            custom_headers,
            Some(self.endpoint.id()),
            Duration::from_secs(5),
        )
        .await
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

        // Wait briefly for our home relay if relays are configured and still connecting
        self.wait_for_relay_if_configured(Duration::from_secs(3)).await;

        // Dial peer directly over Iroh `/scytale/ctrl/1`
        let peer_addr = self.resolve_peer_addr(&contact)?;
        let profile = self.get_active_network_profile();
        let peer_relays: Vec<String> = peer_addr.relay_urls().map(ToString::to_string).collect();
        let peer_ips: Vec<String> = peer_addr.ip_addrs().map(ToString::to_string).collect();
        info!(
            "call {} dialing peer={} ep={} via relays={:?} direct_ips={:?} local_relays=[{}] public_dns={}",
            call_id,
            &contact.peer_id[..contact.peer_id.len().min(12)],
            peer_addr.id.fmt_short(),
            peer_relays,
            peer_ips,
            self.format_local_relay_summary(),
            profile.discovery.enable_public_dns_lookup,
        );

        let conn = match tokio::time::timeout(
            Duration::from_secs(20),
            dial_control_peer(&self.endpoint, peer_addr),
        )
        .await
        {
            Ok(Ok(conn)) => conn,
            Ok(Err(e)) => {
                warn!(
                    "call {} QUIC dial failed to peer={} (local_relays=[{}]): {e}",
                    call_id,
                    &contact.peer_id[..contact.peer_id.len().min(12)],
                    self.format_local_relay_summary()
                );
                self.hangup_call_immediate(&call_id);
                return Err(CoreError::Signaling(e));
            }
            Err(_) => {
                warn!(
                    "call {} QUIC dial timed out after 20s to peer={} (local_relays=[{}])",
                    call_id,
                    &contact.peer_id[..contact.peer_id.len().min(12)],
                    self.format_local_relay_summary()
                );
                self.hangup_call_immediate(&call_id);
                return Err(CoreError::Signaling(
                    scytale_signaling::SignalingError::Iroh(
                        "call peer dial timed out (check both devices share an active relay or have Public DNS enabled)".into(),
                    ),
                ));
            }
        };
        if let Err(e) = send_wire_envelope(&conn, &envelope).await {
            warn!("call {} failed sending CallOffer envelope: {e}", call_id);
            self.hangup_call_immediate(&call_id);
            return Err(CoreError::Signaling(e));
        }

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
            let log_record = CallLogRecord {
                call_id: ctx.call_id.clone(),
                peer_id: ctx.peer_id.clone(),
                outgoing: ctx.outgoing,
                with_video: ctx.with_video,
                started_at_ms: ctx.started_at_ms,
                duration_secs,
                outcome: "ended".into(),
            };
            let snapshot = ctx.snapshot(Some("Local hangup".into()));
            let conn = ctx.control_conn.take();
            let media_drop = ctx.media_session.take();
            let peer_id = ctx.peer_id;
            let cid = ctx.call_id;

            self.emit_sink().on_call_state_changed(snapshot);

            let core_clone = Arc::clone(self);
            tokio::spawn(async move {
                drop(media_drop);
                let _ = core_clone.vault.record_call_log(&log_record);
                if let Some(conn) = conn {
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
                }
            });
        }
    }

    pub fn is_call_terminated(&self) -> bool {
        self.active_terminated
            .read()
            .expect("term rwlock")
            .as_ref()
            .is_some_and(|f| f.load(Ordering::Acquire))
    }

    pub fn set_audio_muted(self: &Arc<Self>, muted: bool) {
        let state_info = {
            let mut active = self.active_call.lock().expect("active call mutex");
            active.as_mut().map(|ctx| {
                ctx.audio_muted = muted;
                if let Some(media) = &ctx.media_session {
                    media.set_audio_muted(muted);
                }
                (
                    ctx.snapshot(None),
                    ctx.call_id.clone(),
                    ctx.peer_id.clone(),
                    ctx.audio_muted,
                    ctx.video_enabled,
                    ctx.control_conn.clone(),
                )
            })
        };
        if let Some((snap, call_id, peer_id, audio_muted, video_enabled, maybe_conn)) = state_info {
            self.emit_sink().on_call_state_changed(snap);
            if let Some(conn) = maybe_conn {
                self.send_state_update_async(call_id, peer_id, audio_muted, video_enabled, conn);
            }
        }
    }

    pub fn set_video_enabled(self: &Arc<Self>, enabled: bool) {
        let state_info = {
            let mut active = self.active_call.lock().expect("active call mutex");
            active.as_mut().map(|ctx| {
                ctx.video_enabled = enabled;
                if let Some(media) = &ctx.media_session {
                    media.set_video_enabled(enabled);
                }
                (
                    ctx.snapshot(None),
                    ctx.call_id.clone(),
                    ctx.peer_id.clone(),
                    ctx.audio_muted,
                    ctx.video_enabled,
                    ctx.control_conn.clone(),
                )
            })
        };
        if let Some((snap, call_id, peer_id, audio_muted, video_enabled, maybe_conn)) = state_info {
            self.emit_sink().on_call_state_changed(snap);
            if let Some(conn) = maybe_conn {
                self.send_state_update_async(call_id, peer_id, audio_muted, video_enabled, conn);
            }
        }
    }

    fn send_state_update_async(
        self: &Arc<Self>,
        call_id: String,
        peer_id: String,
        audio_muted: bool,
        video_enabled: bool,
        conn: Connection,
    ) {
        let core_clone = Arc::clone(self);
        tokio::spawn(async move {
            if let Ok(Some(contact)) = core_clone.vault.get_contact(&peer_id) {
                let msg = ControlMessage {
                    message_id: Uuid::new_v4().to_string(),
                    payload: Some(Payload::StateUpdate(CallStateUpdate {
                        call_id,
                        audio_muted,
                        video_enabled,
                    })),
                };
                if let Ok(env) = core_clone.encrypt_control_message(&contact, &msg) {
                    let _ = tokio::time::timeout(
                        Duration::from_secs(2),
                        send_wire_envelope(&conn, &env),
                    )
                    .await;
                }
            }
        });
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

    // ---- End-to-End Encrypted P2P Messaging (Signal PQXDH + Double Ratchet) ----

    /// Encrypts and sends a 1:1 text message over `libsignal` PQXDH/Double Ratchet.
    /// Persists immediately in SQLCipher, reuses an active call or pooled control connection
    /// (or dials the peer directly over Iroh QUIC), and publishes to optional user-configured
    /// Nostr/WebSocket relays if present.
    pub async fn send_chat_message(
        self: &Arc<Self>,
        peer_id: &str,
        text_utf8: &str,
    ) -> CoreResult<ChatMessageRecord> {
        let trimmed = text_utf8.trim();
        if trimmed.is_empty() {
            return Err(CoreError::InvalidState("message text cannot be empty".into()));
        }
        let contact = self
            .vault
            .get_contact(peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.to_string()))?;

        let msg_id = Uuid::new_v4().to_string();
        let sent_at_ms = now_ms();
        let mut record = ChatMessageRecord {
            message_id: msg_id.clone(),
            peer_id: contact.peer_id.clone(),
            outgoing: true,
            text_utf8: trimmed.to_string(),
            sent_at_ms,
            delivery_state: ChatDeliveryState::Sending,
            read_at_ms: Some(sent_at_ms),
            attachment_name: None,
            attachment_mime: None,
            attachment_size: None,
        };
        self.vault.insert_chat_message(&record)?;

        let final_state = self.transmit_chat_record(&contact, &record).await;
        record.delivery_state = final_state;
        Ok(record)
    }

    /// Encrypts and sends a 1:1 photo or document attachment (with optional text caption)
    /// over `libsignal` PQXDH/Double Ratchet and stores the encrypted payload in SQLCipher.
    pub async fn send_chat_attachment(
        self: &Arc<Self>,
        peer_id: &str,
        caption_utf8: &str,
        file_name: &str,
        mime_type: &str,
        data: Vec<u8>,
    ) -> CoreResult<ChatMessageRecord> {
        if data.is_empty() {
            return Err(CoreError::InvalidState("attachment payload cannot be empty".into()));
        }
        if data.len() > MAX_CHAT_ATTACHMENT_BYTES {
            return Err(CoreError::InvalidState(format!(
                "attachment exceeds {} MiB limit ({} bytes)",
                MAX_CHAT_ATTACHMENT_BYTES / (1024 * 1024),
                data.len()
            )));
        }
        let contact = self
            .vault
            .get_contact(peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.to_string()))?;

        let clean_name = file_name.trim();
        let final_name = if clean_name.is_empty() {
            "attachment.bin".to_string()
        } else {
            clean_name.to_string()
        };
        let clean_mime = mime_type.trim();
        let final_mime = if clean_mime.is_empty() {
            "application/octet-stream".to_string()
        } else {
            clean_mime.to_string()
        };
        let size_bytes = data.len() as u64;
        let msg_id = Uuid::new_v4().to_string();
        let sent_at_ms = now_ms();

        let attachment = ChatAttachmentRecord {
            message_id: msg_id.clone(),
            file_name: final_name.clone(),
            mime_type: final_mime.clone(),
            size_bytes,
            data,
        };
        let mut record = ChatMessageRecord {
            message_id: msg_id.clone(),
            peer_id: contact.peer_id.clone(),
            outgoing: true,
            text_utf8: caption_utf8.trim().to_string(),
            sent_at_ms,
            delivery_state: ChatDeliveryState::Sending,
            read_at_ms: Some(sent_at_ms),
            attachment_name: Some(final_name),
            attachment_mime: Some(final_mime),
            attachment_size: Some(size_bytes),
        };
        self.vault.insert_chat_attachment(&attachment)?;
        self.vault.insert_chat_message(&record)?;

        let final_state = self.transmit_chat_record(&contact, &record).await;
        record.delivery_state = final_state;
        Ok(record)
    }

    /// Loads a stored E2EE chat attachment payload from SQLCipher by `message_id`.
    pub fn get_chat_attachment(&self, message_id: &str) -> CoreResult<Option<ChatAttachmentRecord>> {
        Ok(self.vault.get_chat_attachment(message_id)?)
    }

    /// Retries sending a previously failed outgoing encrypted chat message.
    pub async fn retry_chat_message(
        self: &Arc<Self>,
        message_id: &str,
    ) -> CoreResult<ChatMessageRecord> {
        let mut record = self
            .vault
            .get_chat_message(message_id)?
            .ok_or_else(|| CoreError::InvalidState(format!("chat message {message_id} not found")))?;
        if !record.outgoing {
            return Err(CoreError::InvalidState("cannot retry incoming message".into()));
        }
        let contact = self
            .vault
            .get_contact(&record.peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(record.peer_id.clone()))?;

        let _ = self
            .vault
            .update_chat_delivery_state(&record.message_id, ChatDeliveryState::Sending);
        let final_state = self.transmit_chat_record(&contact, &record).await;
        record.delivery_state = final_state;
        Ok(record)
    }

    pub fn list_chat_messages(
        &self,
        peer_id: &str,
        limit: usize,
    ) -> CoreResult<Vec<ChatMessageRecord>> {
        Ok(self.vault.list_chat_messages(peer_id, limit)?)
    }

    pub fn list_chat_summaries(&self) -> CoreResult<Vec<ChatThreadSummary>> {
        Ok(self.vault.list_chat_summaries()?)
    }

    pub fn mark_chat_read(&self, peer_id: &str) -> CoreResult<()> {
        self.vault.mark_chat_read(peer_id, now_ms())?;
        Ok(())
    }

    async fn transmit_chat_record(
        self: &Arc<Self>,
        contact: &ContactRecord,
        record: &ChatMessageRecord,
    ) -> ChatDeliveryState {
        let stored_attachment = self
            .vault
            .get_chat_attachment(&record.message_id)
            .ok()
            .flatten();
        let has_attachment = stored_attachment.is_some();
        let (attachment_name, attachment_mime, attachment_bytes, attachment_size) =
            match stored_attachment {
                Some(att) => (att.file_name, att.mime_type, att.data, att.size_bytes),
                None => (String::new(), String::new(), Vec::new(), 0),
            };
        let payload_bytes_len = attachment_bytes.len();
        let ctrl_msg = ControlMessage {
            message_id: record.message_id.clone(),
            payload: Some(Payload::ChatEnvelope(ChatEnvelope {
                thread_id: contact.peer_id.clone(),
                text_utf8: record.text_utf8.clone(),
                sent_at_ms: record.sent_at_ms.max(0) as u64,
                is_delivery_receipt: false,
                ack_message_id: String::new(),
                attachment_name,
                attachment_mime,
                attachment_bytes,
                attachment_size,
            })),
        };
        let env = match self.encrypt_control_message(contact, &ctrl_msg) {
            Ok(e) => e,
            Err(e) => {
                warn!("chat encrypt failed for {}: {e}", contact.peer_id);
                let _ = self
                    .vault
                    .update_chat_delivery_state(&record.message_id, ChatDeliveryState::Failed);
                self.emit_sink().on_chat_delivery_updated(
                    contact.peer_id.clone(),
                    record.message_id.clone(),
                    ChatDeliveryState::Failed,
                );
                return ChatDeliveryState::Failed;
            }
        };

        // Best-effort publish to any user-configured serverless signaling relays for small payloads
        // (large encrypted photos/docs travel over direct/Iroh QUIC streams instead of Nostr relays).
        let relay_eligible = payload_bytes_len <= 48 * 1024;
        let has_relays =
            relay_eligible && !self.get_active_network_profile().signaling_endpoints.is_empty();
        if has_relays {
            self.publish_serverless_ring(contact, &env);
        }

        let quic_timeout = if has_attachment {
            Duration::from_secs(20)
        } else {
            Duration::from_secs(6)
        };
        let delivered_over_quic = match self.get_or_dial_peer_control_conn(contact).await {
            Ok(conn) => {
                match tokio::time::timeout(quic_timeout, send_wire_envelope(&conn, &env)).await {
                    Ok(Ok(())) => true,
                    Ok(Err(e)) => {
                        warn!(
                            "chat QUIC send failed to {} ({e}); retrying fresh dial",
                            contact.peer_id
                        );
                        self.evict_chat_conn(&contact.peer_id, conn.stable_id());
                        if let Ok(fresh) = self.dial_and_cache_chat_conn(contact).await {
                            tokio::time::timeout(quic_timeout, send_wire_envelope(&fresh, &env))
                                .await
                                .is_ok_and(|r| r.is_ok())
                        } else {
                            false
                        }
                    }
                    Err(_) => {
                        warn!("chat QUIC send timed out to {}", contact.peer_id);
                        false
                    }
                }
            }
            Err(e) => {
                warn!("chat QUIC dial failed to {}: {e}", contact.peer_id);
                false
            }
        };

        let next_state = if delivered_over_quic || has_relays {
            info!(
                "chat message {} sent to {} (quic={}, relay={}, attachment_bytes={})",
                record.message_id, contact.peer_id, delivered_over_quic, has_relays, payload_bytes_len
            );
            ChatDeliveryState::Sent
        } else {
            ChatDeliveryState::Failed
        };

        // Don't downgrade if a fast delivery receipt already marked it Delivered!
        let current = self
            .vault
            .get_chat_message(&record.message_id)
            .ok()
            .flatten()
            .map(|m| m.delivery_state);
        if current == Some(ChatDeliveryState::Delivered) {
            ChatDeliveryState::Delivered
        } else {
            let _ = self
                .vault
                .update_chat_delivery_state(&record.message_id, next_state);
            self.emit_sink().on_chat_delivery_updated(
                contact.peer_id.clone(),
                record.message_id.clone(),
                next_state,
            );
            next_state
        }
    }

    async fn get_or_dial_peer_control_conn(
        self: &Arc<Self>,
        contact: &ContactRecord,
    ) -> CoreResult<Connection> {
        // 1. Reuse active call's control connection if currently calling this peer
        if let Ok(active) = self.active_call.lock()
            && let Some(ctx) = active.as_ref()
            && ctx.peer_id == contact.peer_id
            && let Some(conn) = &ctx.control_conn
            && conn.close_reason().is_none()
        {
            return Ok(conn.clone());
        }

        // 2. Reuse pooled live chat connection if still open
        if let Ok(guard) = self.peer_chat_conns.read()
            && let Some(conn) = guard.get(&contact.peer_id)
            && conn.close_reason().is_none()
        {
            return Ok(conn.clone());
        }

        // 3. Dial fresh QUIC control connection & start reader for receipts/replies
        self.dial_and_cache_chat_conn(contact).await
    }

    async fn dial_and_cache_chat_conn(
        self: &Arc<Self>,
        contact: &ContactRecord,
    ) -> CoreResult<Connection> {
        self.wait_for_relay_if_configured(Duration::from_secs(3)).await;
        let peer_addr = self.resolve_peer_addr(contact)?;
        let peer_relays: Vec<String> = peer_addr.relay_urls().map(ToString::to_string).collect();
        let conn = tokio::time::timeout(
            Duration::from_secs(15),
            dial_control_peer(&self.endpoint, peer_addr),
        )
        .await
        .map_err(|_| {
            CoreError::Signaling(scytale_signaling::SignalingError::Iroh(format!(
                "chat peer dial timed out after 15s (dialed_relays={:?}, local_relays=[{}])",
                peer_relays,
                self.format_local_relay_summary()
            )))
        })??;

        if let Ok(mut guard) = self.peer_chat_conns.write() {
            guard.insert(contact.peer_id.clone(), conn.clone());
        }

        let core_clone = Arc::clone(self);
        let conn_reader = conn.clone();
        tokio::spawn(async move {
            core_clone.drive_control_connection(conn_reader).await;
        });

        Ok(conn)
    }

    fn evict_chat_conn(&self, peer_id: &str, stable_id: usize) {
        if let Ok(mut guard) = self.peer_chat_conns.write()
            && guard.get(peer_id).is_some_and(|c| c.stable_id() == stable_id)
        {
            guard.remove(peer_id);
        }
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
        if let Ok(mut conns) = self.peer_chat_conns.write() {
            conns.clear();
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
                            warn!("incoming iroh handshake failed: {e}");
                            return;
                        }
                    };
                    let alpn = conn.alpn();
                    if alpn == CONTROL_ALPN {
                        info!(
                            "accepted control conn id={} from {}",
                            conn.stable_id(),
                            conn.remote_id()
                        );
                        core_conn.drive_control_connection(conn).await;
                    } else if alpn == MOQ_MEDIA_ALPN {
                        info!(
                            "accepted MoQ media conn id={} from {}",
                            conn.stable_id(),
                            conn.remote_id()
                        );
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
        let conn_id = conn.stable_id();
        loop {
            let env = tokio::select! {
                _ = self.shutdown.cancelled() => break,
                res = recv_wire_envelope(&conn) => match res {
                    Ok(env) => env,
                    Err(e) => {
                        let reason = conn.close_reason().map(|r| format!("{r:?}")).unwrap_or_else(|| "none".into());
                        warn!("control conn id={conn_id} from {remote_ep} closed: {e} (quic_close={reason})");
                        break;
                    }
                }
            };

            if let Err(e) = self.handle_wire_envelope(&conn, remote_ep_bytes, env).await {
                warn!("failed processing wire envelope from {remote_ep}: {e}");
            }
        }

        // Clean up any pooled chat reference pointing at this closed connection
        if let Ok(mut guard) = self.peer_chat_conns.write() {
            guard.retain(|_, c| c.stable_id() != conn_id);
        }

        // Only terminate an active call if THIS EXACT control connection (`stable_id`) owned it!
        // Closing a separate chat or stale connection must never tear down an active call.
        let orphaned = {
            let mut active = self.active_call.lock().expect("active call mutex");
            if active.as_ref().is_some_and(|c| {
                c.peer_endpoint_id == remote_ep_bytes
                    && c.control_conn
                        .as_ref()
                        .is_some_and(|cc| cc.stable_id() == conn_id)
            }) {
                active.take()
            } else {
                None
            }
        };
        if let Some(mut ctx) = orphaned {
            let reason = conn
                .close_reason()
                .map(|r| format!("{r:?}"))
                .unwrap_or_else(|| "connection closed".into());
            warn!(
                "active call {} orphaned by control conn id={conn_id} close ({reason})",
                ctx.call_id
            );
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
                info!("received Signal CallOffer call_id={} video={}", offer.call_id, offer.with_video);
                self.handle_incoming_offer(conn.clone(), remote_ep_bytes, &env.sender_identity_key, offer)
                    .await?;
            }
            Payload::CallAnswer(answer) => {
                info!("received Signal CallAnswer call_id={} accepted={}", answer.call_id, answer.accepted);
                self.handle_incoming_answer(remote_ep_bytes, answer).await?;
            }
            Payload::MediaKeyRotate(rot) => {
                info!("received SFrame MediaKeyRotate call_id={} kid={}", rot.call_id, rot.new_key_id);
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
                debug!(
                    "received StateUpdate call_id={call_id} remote_muted={audio_muted} remote_video={video_enabled}"
                );
                let snap = {
                    let mut active = self.active_call.lock().expect("active call mutex");
                    if let Some(ctx) = active.as_mut()
                        && ctx.call_id == call_id
                    {
                        ctx.remote_audio_muted = audio_muted;
                        ctx.remote_video_enabled = video_enabled;
                        Some(ctx.snapshot(None))
                    } else {
                        None
                    }
                };
                if let Some(snap) = snap {
                    self.emit_sink().on_call_state_changed(snap);
                }
            }
            Payload::CallHangup(hangup) => {
                info!("received Signal CallHangup call_id={}", hangup.call_id);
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
            Payload::ChatEnvelope(chat) => {
                self.handle_incoming_chat(
                    conn,
                    remote_ep_bytes,
                    &env.sender_identity_key,
                    msg.message_id,
                    chat,
                )
                .await?;
            }
            Payload::PrekeyReplenish(_) => {
                debug!("received prekey replenish control payload");
            }
        }
        Ok(())
    }

    async fn handle_incoming_chat(
        self: &Arc<Self>,
        conn: &Connection,
        remote_ep_bytes: [u8; 32],
        sender_identity_bytes: &[u8],
        message_id: String,
        chat: ChatEnvelope,
    ) -> CoreResult<()> {
        let sender_key = IdentityKey::decode(sender_identity_bytes)?;
        let peer_id = peer_id_from_identity_key(&sender_key);
        let contact = self
            .vault
            .get_contact(&peer_id)?
            .ok_or_else(|| CoreError::ContactNotFound(peer_id.clone()))?;

        if contact.iroh_endpoint_id != remote_ep_bytes {
            warn!("rejected chat envelope with mismatched Iroh endpoint from {peer_id}");
            return Err(CoreError::ChannelBindingFailed(message_id));
        }

        // Cache this live peer connection so replies & receipts are instant.
        if let Ok(mut guard) = self.peer_chat_conns.write() {
            guard.insert(peer_id.clone(), conn.clone());
        }

        if chat.is_delivery_receipt {
            let ack_id = chat.ack_message_id;
            if !ack_id.is_empty() {
                let _ = self
                    .vault
                    .update_chat_delivery_state(&ack_id, ChatDeliveryState::Delivered);
                self.emit_sink().on_chat_delivery_updated(
                    peer_id,
                    ack_id,
                    ChatDeliveryState::Delivered,
                );
            }
            return Ok(());
        }

        let sent_at_ms = if chat.sent_at_ms > 0 {
            chat.sent_at_ms as i64
        } else {
            now_ms()
        };
        let (attachment_name, attachment_mime, attachment_size) = if !chat.attachment_bytes.is_empty()
        {
            if chat.attachment_bytes.len() > MAX_CHAT_ATTACHMENT_BYTES {
                warn!(
                    "rejected oversized chat attachment ({} bytes) from {peer_id}",
                    chat.attachment_bytes.len()
                );
                return Err(CoreError::InvalidState(
                    "incoming chat attachment exceeds 8 MiB limit".into(),
                ));
            }
            let file_name = if chat.attachment_name.trim().is_empty() {
                "attachment.bin".to_string()
            } else {
                chat.attachment_name.trim().to_string()
            };
            let mime_type = if chat.attachment_mime.trim().is_empty() {
                "application/octet-stream".to_string()
            } else {
                chat.attachment_mime.trim().to_string()
            };
            let size_bytes = chat.attachment_bytes.len() as u64;
            let attachment = ChatAttachmentRecord {
                message_id: message_id.clone(),
                file_name: file_name.clone(),
                mime_type: mime_type.clone(),
                size_bytes,
                data: chat.attachment_bytes,
            };
            self.vault.insert_chat_attachment(&attachment)?;
            (Some(file_name), Some(mime_type), Some(size_bytes))
        } else {
            (None, None, None)
        };
        let record = ChatMessageRecord {
            message_id: message_id.clone(),
            peer_id: peer_id.clone(),
            outgoing: false,
            text_utf8: chat.text_utf8,
            sent_at_ms,
            delivery_state: ChatDeliveryState::Delivered,
            read_at_ms: None,
            attachment_name,
            attachment_mime,
            attachment_size,
        };
        let inserted = self.vault.insert_chat_message(&record)?;
        if inserted {
            info!(
                "received E2EE chat message {} from {} (attachment={:?})",
                record.message_id, peer_id, record.attachment_name
            );
            self.emit_sink().on_chat_message_received(record);
        }

        // Send best-effort encrypted delivery receipt back over the live control connection
        let receipt = ControlMessage {
            message_id: Uuid::new_v4().to_string(),
            payload: Some(Payload::ChatEnvelope(ChatEnvelope {
                thread_id: peer_id,
                text_utf8: String::new(),
                sent_at_ms: now_ms() as u64,
                is_delivery_receipt: true,
                ack_message_id: message_id,
                attachment_name: String::new(),
                attachment_mime: String::new(),
                attachment_bytes: Vec::new(),
                attachment_size: 0,
            })),
        };
        if let Ok(receipt_env) = self.encrypt_control_message(&contact, &receipt) {
            let _ = tokio::time::timeout(
                Duration::from_secs(2),
                send_wire_envelope(conn, &receipt_env),
            )
            .await;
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

    async fn wait_for_relay_if_configured(&self, max_wait: Duration) {
        let profile = self.get_active_network_profile();
        let expects_relay = match &profile.iroh_relay_policy {
            IrohRelayPolicy::Disabled => false,
            IrohRelayPolicy::CustomOnly { relays } => relays.iter().any(|r| r.enabled),
            IrohRelayPolicy::DefaultPlusCustom { .. } => true,
        };
        if !expects_relay {
            return;
        }
        if self.endpoint.addr().relay_urls().next().is_some() {
            return;
        }
        info!(
            "waiting up to {}ms for home relay before dialing (profile='{}')",
            max_wait.as_millis(),
            profile.name
        );
        if tokio::time::timeout(max_wait, self.endpoint.online())
            .await
            .is_err()
        {
            warn!(
                "home relay not yet connected after {}ms (local_relays=[{}])",
                max_wait.as_millis(),
                self.format_local_relay_summary()
            );
        }
    }

    fn format_local_relay_summary(&self) -> String {
        let statuses = snapshot_relay_statuses(&self.endpoint);
        if statuses.is_empty() {
            return "none".to_string();
        }
        statuses
            .into_iter()
            .map(|s| {
                if s.connected {
                    format!("{}=connected", s.url)
                } else if let Some(denied) = s.auth_denied_reason {
                    format!("{}=auth_denied({denied})", s.url)
                } else if let Some(err) = s.last_error {
                    format!("{}=err({err})", s.url)
                } else {
                    format!("{}=connecting", s.url)
                }
            })
            .collect::<Vec<_>>()
            .join(", ")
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
        let mut addr = EndpointAddr::from(ep_id);

        // 1. Attach any HTTP(S) Iroh relay hints embedded in the contact's pairing card
        for raw_hint in &contact.relay_hints {
            let trimmed = raw_hint.trim();
            if (trimmed.starts_with("https://") || trimmed.starts_with("http://"))
                && let Ok(relay_url) = RelayUrl::from_str(trimmed)
            {
                addr = addr.with_relay_url(relay_url);
            }
        }

        // 2. Attach our active profile's enabled custom relays (and default n0 relays when
        //    DefaultPlusCustom is selected) so peers sharing relays can dial each other even
        //    when Public DNS/Pkarr lookup is disabled
        let profile = self.get_active_network_profile();
        match &profile.iroh_relay_policy {
            IrohRelayPolicy::CustomOnly { relays } => {
                for relay in relays.iter().filter(|r| r.enabled) {
                    if let Ok(relay_url) = RelayUrl::from_str(relay.url.trim()) {
                        addr = addr.with_relay_url(relay_url);
                    }
                }
            }
            IrohRelayPolicy::DefaultPlusCustom { relays } => {
                for relay in relays.iter().filter(|r| r.enabled) {
                    if let Ok(relay_url) = RelayUrl::from_str(relay.url.trim()) {
                        addr = addr.with_relay_url(relay_url);
                    }
                }
                for default_url in default_relay_urls() {
                    addr = addr.with_relay_url(default_url);
                }
            }
            IrohRelayPolicy::Disabled => {}
        }

        // 3. Also attach our currently connected home relay URL(s) as fallback rendezvous
        for home_relay in self.endpoint.addr().relay_urls() {
            addr = addr.with_relay_url(home_relay.clone());
        }

        Ok(addr)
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
