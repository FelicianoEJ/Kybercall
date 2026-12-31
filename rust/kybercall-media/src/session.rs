use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bytes::Bytes;
use iroh::{Endpoint, EndpointAddr};
use moq_net::frame::Frame;
use moq_net::setup::Token;
use moq_net::{Timescale, Timestamp, origin, track};
use moq_transport_iroh::Transport;
use kybercall_crypto::{CallMediaSecret, MediaTrackKind, SFrameMediaReceiver, SFrameMediaSender};
use tokio::sync::mpsc;
use tokio_util::sync::CancellationToken;
use tracing::{debug, warn};

use crate::error::{MediaError, MediaResult};
use crate::{AUDIO_TRACK_NAME, VIDEO_TRACK_NAME};

/// Decrypted, SFrame-authenticated real-time media frame ready for platform decoder playback.
#[derive(Clone, Debug)]
pub struct DecryptedMediaFrame {
    pub track: MediaTrackKind,
    pub timestamp_ms: u64,
    pub is_keyframe: bool,
    pub payload: Vec<u8>,
}

/// Live encrypted media session statistics.
#[derive(Clone, Debug, Default)]
pub struct MediaStatsSnapshot {
    pub audio_tx_frames: u64,
    pub audio_rx_frames: u64,
    pub video_tx_frames: u64,
    pub video_rx_frames: u64,
    pub dropped_auth_frames: u64,
}

/// Manages one peer's bidirectional SFrame-encrypted Media over QUIC (`moq-lite-07`) session
/// over an authenticated Iroh connection.
///
/// Security invariants:
/// 1. Every outgoing audio/video frame is encrypted with RFC 9605 SFrame BEFORE touching MoQ.
/// 2. Every incoming MoQ frame is SFrame-authenticated (with replay guard) BEFORE leaving Rust.
/// 3. `terminate_immediately()` flips a lock-free `AtomicBool` and cancels the `CancellationToken`
///    independent of any signaling/FSM queues (mitigating CVE-2026-113380 class lingering streams).
pub struct EncryptedMoqSession {
    call_id: String,
    terminated: Arc<AtomicBool>,
    cancel: CancellationToken,
    audio_muted: Arc<AtomicBool>,
    video_enabled: Arc<AtomicBool>,
    audio_tx: Arc<Mutex<SFrameMediaSender>>,
    video_tx: Arc<Mutex<SFrameMediaSender>>,
    audio_rx_cipher: Arc<Mutex<SFrameMediaReceiver>>,
    video_rx_cipher: Arc<Mutex<SFrameMediaReceiver>>,
    audio_track: Mutex<track::Producer>,
    video_track: Mutex<track::Producer>,
    active_video_group: Mutex<Option<moq_net::group::Producer>>,
    next_audio_ts: AtomicU64,
    next_video_ts: AtomicU64,
    audio_tx_frames: Arc<AtomicU64>,
    audio_rx_frames: Arc<AtomicU64>,
    video_tx_frames: Arc<AtomicU64>,
    video_rx_frames: Arc<AtomicU64>,
    dropped_auth_frames: Arc<AtomicU64>,
    _local_route: origin::Route,
    _session: moq_net::Session,
}

impl EncryptedMoqSession {
    /// Dials a peer on `moq_transport_iroh::ALPN`, presents the `libsignal`-negotiated
    /// `moq_auth_token` in MoQ SETUP, publishes our SFrame-encrypted tracks, and subscribes
    /// to the remote peer's SFrame-encrypted tracks.
    #[allow(clippy::too_many_arguments)]
    pub async fn connect_caller(
        endpoint: &Endpoint,
        peer: impl Into<EndpointAddr>,
        call_id: String,
        moq_auth_token: Vec<u8>,
        local_identity_key: Vec<u8>,
        remote_identity_key: Vec<u8>,
        tx_key_id: u64,
        tx_secret: &CallMediaSecret,
        rx_key_id: u64,
        rx_secret: &CallMediaSecret,
        with_video: bool,
        terminated: Arc<AtomicBool>,
    ) -> MediaResult<(Arc<Self>, mpsc::Receiver<DecryptedMediaFrame>)> {
        let transport = Transport::connect(endpoint, peer)
            .await
            .map_err(|e| MediaError::Transport(e.to_string()))?;

        let (pub_origin, pub_driver) = origin::Producer::new(origin::Config::default());
        tokio::spawn(moq_net::clock::run(pub_driver));
        let (sub_origin, sub_driver) = origin::Producer::new(origin::Config::default());
        tokio::spawn(moq_net::clock::run(sub_driver));

        let local_path = format!("kybercall/{call_id}/caller");
        let remote_path = format!("kybercall/{call_id}/callee");

        let (local_route, audio_track, video_track) = create_media_tracks(&pub_origin, &local_path)?;

        let token = Token {
            kind: Token::OUT_OF_BAND,
            value: moq_auth_token,
        };
        let (session, driver) = moq_net::Client::new()
            .with_token(token)
            .with_publisher(pub_origin.consume())
            .with_subscriber(sub_origin.clone())
            .connect(moq_net::clock::Instant::now(), transport)
            .await
            .map_err(|e| MediaError::Moq(e.to_string()))?;
        tokio::spawn(moq_net::clock::run(driver));

        Self::finish_setup(
            call_id,
            local_identity_key,
            remote_identity_key,
            tx_key_id,
            tx_secret,
            rx_key_id,
            rx_secret,
            with_video,
            terminated,
            local_route,
            audio_track,
            video_track,
            sub_origin,
            remote_path,
            session,
        )
    }

    /// Accepts an incoming Iroh MoQ connection, strictly validates the `libsignal`-negotiated
    /// `expected_auth_token` before admitting the session, and starts encrypted track exchange.
    #[allow(clippy::too_many_arguments)]
    pub async fn accept_callee(
        connection: iroh::endpoint::Connection,
        call_id: String,
        expected_auth_token: &[u8],
        local_identity_key: Vec<u8>,
        remote_identity_key: Vec<u8>,
        tx_key_id: u64,
        tx_secret: &CallMediaSecret,
        rx_key_id: u64,
        rx_secret: &CallMediaSecret,
        with_video: bool,
        terminated: Arc<AtomicBool>,
    ) -> MediaResult<(Arc<Self>, mpsc::Receiver<DecryptedMediaFrame>)> {
        let transport = Transport::new(connection)
            .map_err(|e| MediaError::Transport(e.to_string()))?;

        let (pub_origin, pub_driver) = origin::Producer::new(origin::Config::default());
        tokio::spawn(moq_net::clock::run(pub_driver));
        let (sub_origin, sub_driver) = origin::Producer::new(origin::Config::default());
        tokio::spawn(moq_net::clock::run(sub_driver));

        let local_path = format!("kybercall/{call_id}/callee");
        let remote_path = format!("kybercall/{call_id}/caller");

        let (local_route, audio_track, video_track) = create_media_tracks(&pub_origin, &local_path)?;

        let handshake = moq_net::Server::new()
            .with_publisher(pub_origin.consume())
            .with_subscriber(sub_origin.clone())
            .handshake(moq_net::clock::Instant::now(), transport)
            .await
            .map_err(|e| MediaError::Moq(e.to_string()))?;

        let presented = handshake.token().map(|t| t.value.as_slice());
        if presented != Some(expected_auth_token) {
            return Err(MediaError::UnauthorizedToken);
        }

        let (session, driver) = handshake
            .ok()
            .await
            .map_err(|e| MediaError::Moq(e.to_string()))?;
        tokio::spawn(moq_net::clock::run(driver));

        Self::finish_setup(
            call_id,
            local_identity_key,
            remote_identity_key,
            tx_key_id,
            tx_secret,
            rx_key_id,
            rx_secret,
            with_video,
            terminated,
            local_route,
            audio_track,
            video_track,
            sub_origin,
            remote_path,
            session,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn finish_setup(
        call_id: String,
        local_identity_key: Vec<u8>,
        remote_identity_key: Vec<u8>,
        tx_key_id: u64,
        tx_secret: &CallMediaSecret,
        rx_key_id: u64,
        rx_secret: &CallMediaSecret,
        with_video: bool,
        terminated: Arc<AtomicBool>,
        local_route: origin::Route,
        audio_track: track::Producer,
        video_track: track::Producer,
        sub_origin: origin::Producer,
        remote_path: String,
        session: moq_net::Session,
    ) -> MediaResult<(Arc<Self>, mpsc::Receiver<DecryptedMediaFrame>)> {
        let cancel = CancellationToken::new();

        let audio_tx = Arc::new(Mutex::new(SFrameMediaSender::new(
            call_id.clone(),
            local_identity_key.clone(),
            MediaTrackKind::Audio,
            tx_key_id,
            tx_secret,
            terminated.clone(),
        )?));
        let video_tx = Arc::new(Mutex::new(SFrameMediaSender::new(
            call_id.clone(),
            local_identity_key,
            MediaTrackKind::Video,
            tx_key_id,
            tx_secret,
            terminated.clone(),
        )?));

        let audio_rx_cipher = Arc::new(Mutex::new(SFrameMediaReceiver::new(
            call_id.clone(),
            remote_identity_key.clone(),
            MediaTrackKind::Audio,
            rx_key_id,
            rx_secret,
            terminated.clone(),
        )?));
        let video_rx_cipher = Arc::new(Mutex::new(SFrameMediaReceiver::new(
            call_id.clone(),
            remote_identity_key,
            MediaTrackKind::Video,
            rx_key_id,
            rx_secret,
            terminated.clone(),
        )?));

        let audio_rx_frames = Arc::new(AtomicU64::new(0));
        let video_rx_frames = Arc::new(AtomicU64::new(0));
        let dropped_auth_frames = Arc::new(AtomicU64::new(0));

        let (frame_tx, frame_rx) = mpsc::channel(128);

        // Background subscriber resolving remote MoQ broadcast & decrypting SFrame tracks
        spawn_remote_track_reader(
            sub_origin,
            remote_path,
            audio_rx_cipher.clone(),
            video_rx_cipher.clone(),
            audio_rx_frames.clone(),
            video_rx_frames.clone(),
            dropped_auth_frames.clone(),
            terminated.clone(),
            cancel.clone(),
            frame_tx,
        );

        let handle = Arc::new(Self {
            call_id,
            terminated,
            cancel,
            audio_muted: Arc::new(AtomicBool::new(false)),
            video_enabled: Arc::new(AtomicBool::new(with_video)),
            audio_tx,
            video_tx,
            audio_rx_cipher,
            video_rx_cipher,
            audio_track: Mutex::new(audio_track),
            video_track: Mutex::new(video_track),
            active_video_group: Mutex::new(None),
            next_audio_ts: AtomicU64::new(1),
            next_video_ts: AtomicU64::new(1),
            audio_tx_frames: Arc::new(AtomicU64::new(0)),
            audio_rx_frames,
            video_tx_frames: Arc::new(AtomicU64::new(0)),
            video_rx_frames,
            dropped_auth_frames,
            _local_route: local_route,
            _session: session,
        });

        Ok((handle, frame_rx))
    }

    pub fn call_id(&self) -> &str {
        &self.call_id
    }

    pub fn set_audio_muted(&self, muted: bool) {
        self.audio_muted.store(muted, Ordering::Release);
    }

    pub fn set_video_enabled(&self, enabled: bool) {
        self.video_enabled.store(enabled, Ordering::Release);
        if !enabled {
            let mut active = self.active_video_group.lock().expect("video group mutex");
            if let Some(group) = active.take() {
                let _ = group.finish();
            }
        }
    }

    /// Encrypts one encoded Opus audio frame with RFC 9605 SFrame and publishes it as an
    /// independent MoQ group so dropped video packets never block voice delivery.
    pub fn send_audio_frame(&self, opus_bytes: &[u8], timestamp_ms: u64) -> MediaResult<()> {
        if self.terminated.load(Ordering::Acquire) {
            return Err(MediaError::Terminated);
        }
        if self.audio_muted.load(Ordering::Acquire) || opus_bytes.is_empty() {
            return Ok(());
        }

        let encrypted = {
            let mut sender = self.audio_tx.lock().expect("audio tx cipher mutex");
            sender.encrypt_frame(opus_bytes, &[])?
        };

        let ts_val = monotonic_ts(&self.next_audio_ts, timestamp_ms);
        let ts = Timestamp::new(ts_val, Timescale::MILLI)
            .map_err(|e| MediaError::Moq(format!("bad audio timestamp: {e}")))?;

        let track = self.audio_track.lock().expect("audio track mutex");
        let group = track
            .append_group(Frame::new(ts, Bytes::from(encrypted)))
            .map_err(|e| MediaError::Moq(format!("audio append_group: {e}")))?;
        group
            .finish()
            .map_err(|e| MediaError::Moq(format!("audio group finish: {e}")))?;
        self.audio_tx_frames.fetch_add(1, Ordering::Relaxed);
        Ok(())
    }

    /// Encrypts one encoded H.264 video frame with RFC 9605 SFrame and publishes it on the
    /// video MoQ track (starting a new independent QUIC group stream on every keyframe).
    pub fn send_video_frame(
        &self,
        h264_bytes: &[u8],
        timestamp_ms: u64,
        is_keyframe: bool,
    ) -> MediaResult<()> {
        if self.terminated.load(Ordering::Acquire) {
            return Err(MediaError::Terminated);
        }
        if !self.video_enabled.load(Ordering::Acquire) || h264_bytes.is_empty() {
            return Ok(());
        }

        // 1-byte authenticated metadata prefix marks keyframe vs delta frame for the decoder.
        let meta = [u8::from(is_keyframe)];
        let encrypted = {
            let mut sender = self.video_tx.lock().expect("video tx cipher mutex");
            sender.encrypt_frame(h264_bytes, &meta)?
        };

        let ts_val = monotonic_ts(&self.next_video_ts, timestamp_ms);
        let ts = Timestamp::new(ts_val, Timescale::MILLI)
            .map_err(|e| MediaError::Moq(format!("bad video timestamp: {e}")))?;

        let mut active_group = self.active_video_group.lock().expect("video group mutex");
        if is_keyframe || active_group.is_none() {
            if let Some(prev) = active_group.take() {
                let _ = prev.finish();
            }
            let track = self.video_track.lock().expect("video track mutex");
            let new_group = track
                .append_group(Frame::new(ts, Bytes::from(encrypted)))
                .map_err(|e| MediaError::Moq(format!("video append_group: {e}")))?;
            *active_group = Some(new_group);
        } else if let Some(group) = active_group.as_mut() {
            group
                .write_frame(Frame::new(ts, Bytes::from(encrypted)))
                .map_err(|e| MediaError::Moq(format!("video write_frame: {e}")))?;
        }
        self.video_tx_frames.fetch_add(1, Ordering::Relaxed);
        Ok(())
    }

    /// Rotates outgoing SFrame encryption keys for both audio and video tracks.
    pub fn rotate_tx_key(&self, new_key_id: u64, new_secret: &CallMediaSecret) -> MediaResult<()> {
        self.audio_tx
            .lock()
            .expect("audio tx cipher mutex")
            .rotate_key(new_key_id, new_secret)?;
        self.video_tx
            .lock()
            .expect("video tx cipher mutex")
            .rotate_key(new_key_id, new_secret)?;
        Ok(())
    }

    /// Installs a newly rotated remote peer SFrame decryption key while preserving the
    /// immediate predecessor for in-flight QUIC packets.
    pub fn install_rx_key(&self, new_key_id: u64, new_secret: &CallMediaSecret) -> MediaResult<()> {
        self.audio_rx_cipher
            .lock()
            .expect("audio rx cipher mutex")
            .install_key(new_key_id, new_secret)?;
        self.video_rx_cipher
            .lock()
            .expect("video rx cipher mutex")
            .install_key(new_key_id, new_secret)?;
        Ok(())
    }

    pub fn stats(&self) -> MediaStatsSnapshot {
        MediaStatsSnapshot {
            audio_tx_frames: self.audio_tx_frames.load(Ordering::Relaxed),
            audio_rx_frames: self.audio_rx_frames.load(Ordering::Relaxed),
            video_tx_frames: self.video_tx_frames.load(Ordering::Relaxed),
            video_rx_frames: self.video_rx_frames.load(Ordering::Relaxed),
            dropped_auth_frames: self.dropped_auth_frames.load(Ordering::Relaxed),
        }
    }

    /// Out-of-band atomic teardown guard: halts all media encrypt/decrypt, clears keys,
    /// finishes active MoQ groups, and cancels background reader tasks immediately.
    pub fn terminate_immediately(&self) {
        self.terminated.store(true, Ordering::Release);
        self.cancel.cancel();
        if let Ok(mut active) = self.active_video_group.lock()
            && let Some(group) = active.take()
        {
            let _ = group.finish();
        }
        if let Ok(mut rx) = self.audio_rx_cipher.lock() {
            rx.clear_keys();
        }
        if let Ok(mut rx) = self.video_rx_cipher.lock() {
            rx.clear_keys();
        }
    }
}

fn create_media_tracks(
    pub_origin: &origin::Producer,
    broadcast_path: &str,
) -> MediaResult<(origin::Route, track::Producer, track::Producer)> {
    let route = pub_origin
        .route(broadcast_path, moq_net::origin::RouteOptions::default())
        .map_err(|e| MediaError::Moq(format!("route broadcast: {e}")))?;
    let audio_track = route
        .broadcast()
        .create_track(
            AUDIO_TRACK_NAME,
            track::Info::default()
                .with_timescale(Timescale::MILLI)
                .with_priority(10),
        )
        .ok_or_else(|| MediaError::Moq("failed to create audio track".into()))?;
    let video_track = route
        .broadcast()
        .create_track(
            VIDEO_TRACK_NAME,
            track::Info::default()
                .with_timescale(Timescale::MILLI)
                .with_priority(1),
        )
        .ok_or_else(|| MediaError::Moq("failed to create video track".into()))?;
    route
        .announce()
        .map_err(|e| MediaError::Moq(format!("announce broadcast: {e}")))?;
    Ok((route, audio_track, video_track))
}

#[allow(clippy::too_many_arguments)]
fn spawn_remote_track_reader(
    sub_origin: origin::Producer,
    remote_path: String,
    audio_rx_cipher: Arc<Mutex<SFrameMediaReceiver>>,
    video_rx_cipher: Arc<Mutex<SFrameMediaReceiver>>,
    audio_rx_frames: Arc<AtomicU64>,
    video_rx_frames: Arc<AtomicU64>,
    dropped_auth_frames: Arc<AtomicU64>,
    terminated: Arc<AtomicBool>,
    cancel: CancellationToken,
    frame_tx: mpsc::Sender<DecryptedMediaFrame>,
) {
    tokio::spawn(async move {
        let mut follower = match sub_origin.consume().follow(remote_path.as_str(), None) {
            Ok(f) => f,
            Err(e) => {
                warn!("failed to follow remote broadcast {remote_path}: {e}");
                return;
            }
        };

        let remote_broadcast = tokio::select! {
            _ = cancel.cancelled() => return,
            res = tokio::time::timeout(Duration::from_secs(15), follower.available()) => {
                match res {
                    Ok(Ok(Some(b))) => b,
                    Ok(Ok(None)) => {
                        debug!("remote broadcast {remote_path} ended before becoming available");
                        return;
                    }
                    Ok(Err(e)) => {
                        debug!("remote broadcast {remote_path} error: {e}");
                        return;
                    }
                    Err(_) => {
                        debug!("remote broadcast {remote_path} timed out");
                        return;
                    }
                }
            }
        };

        // Subscribe to audio track (metadata_len = 0)
        if let Ok(audio_cons) = remote_broadcast.track(AUDIO_TRACK_NAME) {
            let cancel_a = cancel.clone();
            let term_a = terminated.clone();
            let tx_a = frame_tx.clone();
            let cipher_a = audio_rx_cipher;
            let count_a = audio_rx_frames;
            let dropped_a = dropped_auth_frames.clone();
            tokio::spawn(async move {
                let Ok(mut sub) = audio_cons.subscribe(track::Subscription::default()).await else {
                    return;
                };
                loop {
                    let group = tokio::select! {
                        _ = cancel_a.cancelled() => break,
                        g = sub.recv_group() => match g {
                            Ok(Some(group)) => group,
                            _ => break,
                        }
                    };
                    read_group_frames(
                        group,
                        MediaTrackKind::Audio,
                        0,
                        &cipher_a,
                        &count_a,
                        &dropped_a,
                        &term_a,
                        &cancel_a,
                        &tx_a,
                    )
                    .await;
                }
            });
        }

        // Subscribe to video track (metadata_len = 1 keyframe flag byte)
        if let Ok(video_cons) = remote_broadcast.track(VIDEO_TRACK_NAME) {
            let cancel_v = cancel.clone();
            let term_v = terminated.clone();
            let tx_v = frame_tx;
            let cipher_v = video_rx_cipher;
            let count_v = video_rx_frames;
            let dropped_v = dropped_auth_frames;
            tokio::spawn(async move {
                let Ok(mut sub) = video_cons.subscribe(track::Subscription::default()).await else {
                    return;
                };
                loop {
                    let group = tokio::select! {
                        _ = cancel_v.cancelled() => break,
                        g = sub.recv_group() => match g {
                            Ok(Some(group)) => group,
                            _ => break,
                        }
                    };
                    read_group_frames(
                        group,
                        MediaTrackKind::Video,
                        1,
                        &cipher_v,
                        &count_v,
                        &dropped_v,
                        &term_v,
                        &cancel_v,
                        &tx_v,
                    )
                    .await;
                }
            });
        }
    });
}

#[allow(clippy::too_many_arguments)]
async fn read_group_frames(
    mut group: moq_net::group::Consumer,
    track: MediaTrackKind,
    meta_len: usize,
    cipher: &Arc<Mutex<SFrameMediaReceiver>>,
    rx_counter: &Arc<AtomicU64>,
    dropped_counter: &Arc<AtomicU64>,
    terminated: &Arc<AtomicBool>,
    cancel: &CancellationToken,
    out_tx: &mpsc::Sender<DecryptedMediaFrame>,
) {
    loop {
        if terminated.load(Ordering::Acquire) {
            break;
        }
        let frame = tokio::select! {
            _ = cancel.cancelled() => break,
            f = group.read_frame() => match f {
                Ok(Some(frame)) => frame,
                _ => break,
            }
        };

        let raw = frame.payload.as_ref();
        let is_keyframe = meta_len == 1 && raw.first().copied().unwrap_or(0) != 0;
        let decrypted = {
            let mut guard = cipher.lock().expect("rx cipher mutex");
            guard.decrypt_frame(raw, meta_len)
        };

        match decrypted {
            Ok(payload) => {
                rx_counter.fetch_add(1, Ordering::Relaxed);
                let msg = DecryptedMediaFrame {
                    track,
                    timestamp_ms: frame.timestamp.as_millis().unwrap_or(0) as u64,
                    is_keyframe,
                    payload,
                };
                if out_tx.try_send(msg).is_err() {
                    debug!("dropping oldest decrypted frame due to slow consumer");
                }
            }
            Err(e) => {
                dropped_counter.fetch_add(1, Ordering::Relaxed);
                warn!("dropped unauthenticated/replayed SFrame {track:?} packet: {e}");
            }
        }
    }
}

fn monotonic_ts(counter: &AtomicU64, requested_ms: u64) -> u64 {
    let mut prev = counter.load(Ordering::Relaxed);
    loop {
        let next = requested_ms.max(prev.saturating_add(1));
        match counter.compare_exchange_weak(prev, next, Ordering::Relaxed, Ordering::Relaxed) {
            Ok(_) => return next,
            Err(actual) => prev = actual,
        }
    }
}
