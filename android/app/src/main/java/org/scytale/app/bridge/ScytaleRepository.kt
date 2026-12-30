package org.scytale.app.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import android.view.Surface
import androidx.camera.core.ImageProxy
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.scytale.app.logging.LogSource
import org.scytale.app.logging.ScytaleLog
import org.scytale.app.logging.ScytaleLogLevel
import org.scytale.app.logging.ScytaleLogStore
import org.scytale.app.media.AudioCallPipeline
import org.scytale.app.media.VideoCallPipeline
import org.scytale.app.media.VideoCallSettings
import org.scytale.app.security.AndroidKeystoreVault
import org.scytale.app.telecom.ChatNotificationFormat
import org.scytale.app.telecom.ScytaleCallService
import org.scytale.app.telecom.ScytaleMessageNotifier
import org.scytale.app.telecom.ScytaleReachabilityService
import org.scytale.app.telecom.ScytaleTelecomManager
import org.scytale.app.ui.chat.ChatAttachmentHelpers
import org.scytale.app.ui.theme.ScytaleThemeStore
import uniffi.scytale_ffi.FfiCallLogEntry
import uniffi.scytale_ffi.FfiCallNetworkMetrics
import uniffi.scytale_ffi.FfiCallPhase
import uniffi.scytale_ffi.FfiCallStateEvent
import uniffi.scytale_ffi.FfiChatAttachment
import uniffi.scytale_ffi.FfiChatDeliveryState
import uniffi.scytale_ffi.FfiChatMessage
import uniffi.scytale_ffi.FfiChatThreadSummary
import uniffi.scytale_ffi.FfiContactInfo
import uniffi.scytale_ffi.FfiDecryptedMediaFrame
import uniffi.scytale_ffi.FfiEndpointProbeResult
import uniffi.scytale_ffi.FfiHttpHeaderEntry
import uniffi.scytale_ffi.FfiIncomingCallInfo
import uniffi.scytale_ffi.FfiLocalIdentity
import uniffi.scytale_ffi.FfiLogLevel
import uniffi.scytale_ffi.FfiLogRecord
import uniffi.scytale_ffi.FfiMediaTrackKind
import uniffi.scytale_ffi.FfiNetworkProfile
import uniffi.scytale_ffi.FfiNetworkProfileEntry
import uniffi.scytale_ffi.FfiRelayAuthMode
import uniffi.scytale_ffi.FfiRelayStatus
import uniffi.scytale_ffi.FfiSafetyNumberInfo
import uniffi.scytale_ffi.FfiSignalingBackendKind
import uniffi.scytale_ffi.ScytaleEngine
import uniffi.scytale_ffi.ScytaleEventListener
import uniffi.scytale_ffi.setRustLogLevel
import java.io.File
import java.io.FileOutputStream
import java.util.Arrays
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Central Android lifecycle owner bridging the Rust UniFFI [ScytaleEngine], hardware-backed
 * [AndroidKeystoreVault], persistent [ScytaleLogStore], Jetpack Core-Telecom [ScytaleTelecomManager],
 * foreground services, encrypted chat threads, customizable glass theme, and hardware
 * [AudioCallPipeline] / [VideoCallPipeline] into reactive [StateFlow]s.
 */
class ScytaleRepository(private val appContext: Context) : ScytaleEventListener {

    companion object {
        private const val TAG = "ScytaleRepo"
        private const val VAULT_FILENAME = "scytale_vault.sqlite"
        private const val MAX_CACHED_ATTACHMENTS = 24
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hangingUp = AtomicBoolean(false)

    val logStore = ScytaleLogStore(appContext)
    val themeStore = ScytaleThemeStore(appContext)
    private val messageNotifier = ScytaleMessageNotifier(appContext)

    @Volatile
    private var appInForeground: Boolean = false

    @Volatile
    private var activeChatPeerId: String? = null

    private val attachmentCache =
        object : LinkedHashMap<String, FfiChatAttachment>(32, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, FfiChatAttachment>?,
            ): Boolean = size > MAX_CACHED_ATTACHMENTS
        }

    /**
     * Long-lived single-threaded daemon executor for CameraX `ImageAnalysis` callbacks.
     * Kept alive across calls so CameraX teardown never throws `RejectedExecutionException`.
     */
    val cameraAnalysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scytale-camera-analysis").apply { isDaemon = true }
    }

    val keystoreVault = AndroidKeystoreVault(appContext)
    val telecomManager = ScytaleTelecomManager(appContext)

    @Volatile
    private var engine: ScytaleEngine? = null

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError.asStateFlow()

    private val _onboardingComplete = MutableStateFlow(false)
    val onboardingComplete: StateFlow<Boolean> = _onboardingComplete.asStateFlow()

    private val _alwaysReachable = MutableStateFlow(false)
    val alwaysReachable: StateFlow<Boolean> = _alwaysReachable.asStateFlow()

    private val _localIdentity = MutableStateFlow<FfiLocalIdentity?>(null)
    val localIdentity: StateFlow<FfiLocalIdentity?> = _localIdentity.asStateFlow()

    private val _contacts = MutableStateFlow<List<FfiContactInfo>>(emptyList())
    val contacts: StateFlow<List<FfiContactInfo>> = _contacts.asStateFlow()

    private val _chatSummaries = MutableStateFlow<Map<String, FfiChatThreadSummary>>(emptyMap())
    val chatSummaries: StateFlow<Map<String, FfiChatThreadSummary>> = _chatSummaries.asStateFlow()

    private val _chatMessagesByPeer = MutableStateFlow<Map<String, List<FfiChatMessage>>>(emptyMap())
    val chatMessagesByPeer: StateFlow<Map<String, List<FfiChatMessage>>> = _chatMessagesByPeer.asStateFlow()

    private val _callHistory = MutableStateFlow<List<FfiCallLogEntry>>(emptyList())
    val callHistory: StateFlow<List<FfiCallLogEntry>> = _callHistory.asStateFlow()

    private val _networkProfiles = MutableStateFlow<List<FfiNetworkProfileEntry>>(emptyList())
    val networkProfiles: StateFlow<List<FfiNetworkProfileEntry>> = _networkProfiles.asStateFlow()

    private val _activeProfile = MutableStateFlow<FfiNetworkProfile?>(null)
    val activeProfile: StateFlow<FfiNetworkProfile?> = _activeProfile.asStateFlow()

    private val _relayStatuses = MutableStateFlow<List<FfiRelayStatus>>(emptyList())
    val relayStatuses: StateFlow<List<FfiRelayStatus>> = _relayStatuses.asStateFlow()

    private val _activeCall = MutableStateFlow<FfiCallStateEvent?>(null)
    val activeCall: StateFlow<FfiCallStateEvent?> = _activeCall.asStateFlow()

    private val _incomingCall = MutableStateFlow<FfiIncomingCallInfo?>(null)
    val incomingCall: StateFlow<FfiIncomingCallInfo?> = _incomingCall.asStateFlow()

    private val _identityAlert = MutableStateFlow<Pair<String, String>?>(null)
    val identityAlert: StateFlow<Pair<String, String>?> = _identityAlert.asStateFlow()

    private val _metrics = MutableStateFlow<FfiCallNetworkMetrics?>(null)
    val metrics: StateFlow<FfiCallNetworkMetrics?> = _metrics.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _remoteVideoSize = MutableStateFlow(
        VideoCallPipeline.DEFAULT_SHORT_EDGE to VideoCallPipeline.DEFAULT_LONG_EDGE
    )
    val remoteVideoSize: StateFlow<Pair<Int, Int>> = _remoteVideoSize.asStateFlow()

    private val _remoteFrameReceived = MutableStateFlow(false)
    val remoteFrameReceived: StateFlow<Boolean> = _remoteFrameReceived.asStateFlow()

    private val _videoSettings = MutableStateFlow(VideoCallSettings.AUTO_DEFAULT)
    val videoSettings: StateFlow<VideoCallSettings> = _videoSettings.asStateFlow()

    private var metricsPollJob: Job? = null

    val audioPipeline = AudioCallPipeline { frame, tsMs ->
        runCatching { engine?.sendAudioFrame(frame, tsMs.toULong()) }
    }

    val videoPipeline = VideoCallPipeline(
        onRemoteVideoSizeChanged = { w, h ->
            _remoteVideoSize.value = w to h
        },
        onRemoteFrameRendered = {
            if (!_remoteFrameReceived.value) {
                _remoteFrameReceived.value = true
            }
        },
        onEncodedVideoFrame = { h264, tsMs, isKey ->
            runCatching { engine?.sendVideoFrame(h264, tsMs.toULong(), isKey) }
        }
    )

    fun videoDiagnostics(): String = videoPipeline.diagnosticsSummary()

    fun updateVideoSettings(settings: VideoCallSettings, hardwareExposureSupported: Boolean) {
        _videoSettings.value = settings
        videoPipeline.applyVideoSettings(settings, hardwareExposureSupported)
    }

    fun updateLogConfig(enabled: Boolean, minLevel: ScytaleLogLevel, maxSizeBytes: Long) {
        val updated = logStore.updateConfig(enabled, minLevel, maxSizeBytes)
        val rustLvl = if (updated.enabled) updated.minLevel.toFfi() else FfiLogLevel.OFF
        runCatching { setRustLogLevel(rustLvl) }
        ScytaleLog.i(TAG, "Updated log config: enabled=${updated.enabled} level=${updated.minLevel} maxMB=${updated.maxSizeBytes / (1024 * 1024)}")
    }

    fun initializeAsync() {
        if (_initialized.value || engine != null) return
        telecomManager.registerApp()

        scope.launch {
            var rawKey: ByteArray? = null
            try {
                _onboardingComplete.value = keystoreVault.isOnboardingComplete()
                _alwaysReachable.value = keystoreVault.isAlwaysReachableEnabled()

                val cfg = logStore.config.value
                ScytaleAndroidJni.initContext(appContext)
                runCatching {
                    setRustLogLevel(if (cfg.enabled) cfg.minLevel.toFfi() else FfiLogLevel.OFF)
                }

                rawKey = keystoreVault.getOrCreateVaultKey()
                val dbFile = File(appContext.filesDir, VAULT_FILENAME)
                val opened = ScytaleEngine.open(
                    dbPath = dbFile.absolutePath,
                    vaultKey = rawKey,
                    defaultDisplayName = android.os.Build.MODEL ?: "Scytale Android"
                )
                opened.setEventListener(this@ScytaleRepository)
                engine = opened

                refreshAllStateLocked(opened)
                registerConnectivityObserver()
                if (_alwaysReachable.value) {
                    ScytaleReachabilityService.start(
                        appContext,
                        _activeProfile.value?.name ?: "Zero-Server (LAN & Direct)"
                    )
                }
                ScytaleLog.i(TAG, "ScytaleEngine initialized successfully")
                _initialized.value = true
            } catch (t: Throwable) {
                ScytaleLog.e(TAG, "Failed to initialize ScytaleEngine", t)
                _initError.value = t.message ?: "Failed to unlock encrypted Scytale vault"
            } finally {
                // Zeroize unwrapped vault key bytes from JVM heap immediately.
                rawKey?.let { Arrays.fill(it, 0.toByte()) }
            }
        }
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun dismissIdentityAlert() {
        _identityAlert.value = null
    }

    fun completeOnboarding(displayName: String, enableAlwaysReachable: Boolean) {
        scope.launch {
            runCatching {
                val eng = engine ?: return@launch
                if (displayName.isNotBlank()) {
                    eng.updateDisplayName(displayName.trim())
                }
                keystoreVault.setOnboardingComplete(true)
                keystoreVault.setAlwaysReachableEnabled(enableAlwaysReachable)
                _onboardingComplete.value = true
                _alwaysReachable.value = enableAlwaysReachable
                refreshAllStateLocked(eng)
                if (enableAlwaysReachable) {
                    ScytaleReachabilityService.start(
                        appContext,
                        _activeProfile.value?.name ?: "Zero-Server (LAN & Direct)"
                    )
                } else {
                    ScytaleReachabilityService.stop(appContext)
                }
            }.onFailure { _statusBanner.value = it.message }
        }
    }

    fun setAlwaysReachable(enabled: Boolean) {
        scope.launch {
            keystoreVault.setAlwaysReachableEnabled(enabled)
            _alwaysReachable.value = enabled
            if (enabled) {
                ScytaleReachabilityService.start(
                    appContext,
                    _activeProfile.value?.name ?: "Zero-Server (LAN & Direct)"
                )
            } else {
                ScytaleReachabilityService.stop(appContext)
            }
        }
    }

    fun updateDisplayName(name: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                eng.updateDisplayName(name.trim())
                _localIdentity.value = eng.getLocalIdentity()
                _statusBanner.value = "Display name updated"
            }.onFailure { _statusBanner.value = it.message }
        }
    }

    // ---- Contacts, Pairing & Safety Numbers ----

    suspend fun exportContactCard(compact: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val eng = engine ?: error("Engine not ready")
            eng.exportContactCard(compact)
        }
    }

    suspend fun importContactCard(uri: String, aliasOverride: String? = null): Result<FfiContactInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                val info = eng.importContactCard(uri.trim(), aliasOverride?.takeIf { it.isNotBlank() })
                _contacts.value = eng.listContacts()
                _statusBanner.value = "Paired with ${info.alias}"
                info
            }
        }

    suspend fun getSafetyNumber(peerId: String): Result<FfiSafetyNumberInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                eng.getSafetyNumber(peerId)
            }
        }

    suspend fun verifySafetyNumberQr(peerId: String, scannedBytes: ByteArray): Result<Boolean> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                val ok = eng.verifySafetyNumberQr(peerId, scannedBytes)
                if (ok) {
                    _contacts.value = eng.listContacts()
                    _statusBanner.value = "Safety Number verified via QR"
                }
                ok
            }
        }

    suspend fun markContactVerified(peerId: String, verified: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                eng.markContactVerified(peerId, verified)
                _contacts.value = eng.listContacts()
            }
        }

    // ---- Runtime-Extensible Network Profiles & Server Management ----

    fun refreshRelayStatuses() {
        scope.launch {
            runCatching { engine?.listRelayStatuses().orEmpty() }
                .onSuccess { _relayStatuses.value = it }
        }
    }

    private fun scheduleRelayStatusFollowUp() {
        scope.launch {
            refreshRelayStatuses()
            delay(1_500L)
            refreshRelayStatuses()
            delay(2_500L)
            refreshRelayStatuses()
        }
    }

    suspend fun saveAndApplyNetworkProfile(
        profile: FfiNetworkProfile,
        makeActive: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val eng = engine ?: error("Engine not ready")
            eng.saveAndApplyNetworkProfile(profile, makeActive)
            _networkProfiles.value = eng.listNetworkProfiles()
            _activeProfile.value = eng.getActiveNetworkProfile()
            _relayStatuses.value = eng.listRelayStatuses()
            if (makeActive) {
                scheduleRelayStatusFollowUp()
            }
            if (_alwaysReachable.value) {
                ScytaleReachabilityService.start(
                    appContext,
                    _activeProfile.value?.name ?: profile.name
                )
            }
            _statusBanner.value = if (makeActive) {
                "Hot-reloaded network profile: ${profile.name}"
            } else {
                "Saved network profile: ${profile.name}"
            }
        }
    }

    suspend fun activateNetworkProfile(profileId: String): Result<FfiNetworkProfile> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                val active = eng.activateNetworkProfile(profileId)
                _networkProfiles.value = eng.listNetworkProfiles()
                _activeProfile.value = active
                _relayStatuses.value = eng.listRelayStatuses()
                scheduleRelayStatusFollowUp()
                if (_alwaysReachable.value) {
                    ScytaleReachabilityService.start(appContext, active.name)
                }
                _statusBanner.value = "Switched to ${active.name} (zero restart)"
                active
            }
        }

    suspend fun deleteNetworkProfile(profileId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                eng.deleteNetworkProfile(profileId)
                _networkProfiles.value = eng.listNetworkProfiles()
                _activeProfile.value = eng.getActiveNetworkProfile()
                _relayStatuses.value = eng.listRelayStatuses()
                _statusBanner.value = "Deleted profile"
            }
        }

    suspend fun importNetworkProfile(uriOrJson: String): Result<FfiNetworkProfile> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                val imported = eng.importNetworkProfileUri(uriOrJson.trim())
                _networkProfiles.value = eng.listNetworkProfiles()
                _statusBanner.value = "Imported network profile: ${imported.name}"
                imported
            }
        }

    suspend fun exportNetworkProfileUri(
        profileId: String,
        includeSecrets: Boolean = false,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val eng = engine ?: error("Engine not ready")
            eng.exportNetworkProfileUriWithOptions(profileId, includeSecrets)
        }
    }

    suspend fun probeEndpoint(
        url: String,
        kind: FfiSignalingBackendKind?,
    ): FfiEndpointProbeResult = withContext(Dispatchers.IO) {
        val eng = engine ?: return@withContext FfiEndpointProbeResult(
            url = url,
            reachable = false,
            rttMs = null,
            detail = "Engine not initialized"
        )
        eng.probeEndpoint(url.trim(), kind)
    }

    suspend fun probeEndpointWithOptions(
        url: String,
        kind: FfiSignalingBackendKind?,
        authMode: FfiRelayAuthMode?,
        authSecret: String?,
        customHeaders: List<FfiHttpHeaderEntry>,
    ): FfiEndpointProbeResult = withContext(Dispatchers.IO) {
        val eng = engine ?: return@withContext FfiEndpointProbeResult(
            url = url,
            reachable = false,
            rttMs = null,
            detail = "Engine not initialized"
        )
        eng.probeEndpointWithOptions(url.trim(), kind, authMode, authSecret, customHeaders)
    }

    // ---- 1:1 Encrypted Voice & Video Calling ----

    fun startOutgoingCall(contact: FfiContactInfo, withVideo: Boolean) {
        scope.launch {
            val eng = engine ?: return@launch
            ScytaleLog.i(
                TAG,
                "startOutgoingCall peer=${contact.peerId.take(12)} video=$withVideo profile=${_activeProfile.value?.name ?: "none"}"
            )
            try {
                val callId = eng.startCall(contact.peerId, withVideo)
                telecomManager.startTelecomCall(
                    callId = callId,
                    peerAlias = contact.alias,
                    peerId = contact.peerId,
                    outgoing = true,
                    withVideo = withVideo,
                    onSystemAnswer = { },
                    onSystemDisconnect = { hangupImmediate(callId) },
                    onMuteChanged = { muted -> setAudioMuted(muted) },
                )
                ScytaleCallService.showOngoingCall(appContext, callId, contact.alias, withVideo)
            } catch (t: Throwable) {
                ScytaleLog.e(TAG, "startCall failed", t)
                _statusBanner.value = t.message ?: "Failed to dial peer"
                hangupImmediate("")
            }
        }
    }

    fun acceptIncomingCall(callId: String, withVideo: Boolean) {
        scope.launch {
            val eng = engine ?: return@launch
            val pending = _incomingCall.value
            _incomingCall.value = null
            try {
                eng.acceptCall(callId, withVideo)
                telecomManager.markIncomingAnswered(withVideo)
                ScytaleCallService.showOngoingCall(
                    appContext,
                    callId,
                    pending?.peerAlias ?: "Encrypted Peer",
                    withVideo
                )
            } catch (t: Throwable) {
                ScytaleLog.e(TAG, "acceptCall failed", t)
                _statusBanner.value = t.message ?: "Failed to accept call"
                hangupImmediate(callId)
            }
        }
    }

    fun declineIncomingCall(callId: String) {
        _incomingCall.value = null
        audioPipeline.stopImmediate()
        videoPipeline.stopImmediate()
        telecomManager.endTelecomCall(DisconnectCause.REJECTED)
        ScytaleCallService.stopCallService(appContext)
        scope.launch {
            runCatching { engine?.declineCall(callId) }
            refreshHistory()
        }
    }

    /**
     * **CVE-2026-113380 Hardened Immediate Hangup**:
     * Stops local microphone and camera hardware FIRST on the caller's thread, flips Rust's
     * lock-free atomic teardown flag synchronously, releases Telecom & foreground services,
     * and never awaits slow network/FSM cleanup. Re-entrancy guarded so recursive callbacks
     * from Rust or Android Telecom cannot double-release hardware.
     */
    fun hangupImmediate(callId: String = _activeCall.value?.callId.orEmpty()) {
        if (!hangingUp.compareAndSet(false, true)) return
        try {
            // 1. Flip UI state immediately so Compose stops presenting call controls
            _incomingCall.value = null
            _activeCall.value = null
            _metrics.value = null
            _remoteFrameReceived.value = false
            _remoteVideoSize.value =
                VideoCallPipeline.DEFAULT_SHORT_EDGE to VideoCallPipeline.DEFAULT_LONG_EDGE
            metricsPollJob?.cancel()
            metricsPollJob = null

            // 2. Kill mic & camera hardware immediately (zero async wait)
            audioPipeline.stopImmediate()
            videoPipeline.stopImmediate()

            // 3. Flip lock-free Rust SFrame/MoQ termination flag synchronously
            runCatching { engine?.hangupCallImmediate(callId) }

            // 4. Tear down Telecom + CallStyle foreground notification
            telecomManager.endTelecomCall(DisconnectCause.LOCAL)
            ScytaleCallService.stopCallService(appContext)

            scope.launch {
                delay(150)
                refreshHistory()
            }
        } finally {
            hangingUp.set(false)
        }
    }

    fun setAudioMuted(muted: Boolean) {
        audioPipeline.setMuted(muted)
        runCatching { engine?.setAudioMuted(muted) }
    }

    fun setVideoEnabled(enabled: Boolean) {
        if (enabled && _activeCall.value?.withVideo == true && _activeCall.value?.phase == FfiCallPhase.ACTIVE) {
            videoPipeline.startEncoder()
        }
        videoPipeline.setVideoEnabled(enabled)
        runCatching { engine?.setVideoEnabled(enabled) }
    }

    fun rotateMediaKeysNow() {
        scope.launch {
            runCatching {
                val kid = engine?.rotateMediaKeys()
                if (kid != null) {
                    _statusBanner.value = "Rotated SFrame media key to KID #$kid via Double Ratchet"
                }
            }.onFailure { _statusBanner.value = it.message }
        }
    }

    fun attachRemoteVideoSurface(surface: Surface) {
        _remoteFrameReceived.value = false
        videoPipeline.attachRemoteSurface(surface)
    }

    fun detachRemoteVideoSurface() {
        _remoteFrameReceived.value = false
        videoPipeline.detachRemoteSurface()
    }

    fun submitCameraFrame(image: ImageProxy) {
        videoPipeline.encodeCameraFrame(image)
    }

    // ---- ScytaleEventListener (callbacks from Rust Tokio threads) ----

    override fun onCallStateChanged(event: FfiCallStateEvent) {
        if (event.phase == FfiCallPhase.IDLE) {
            if (!event.endReason.isNullOrBlank()) {
                _statusBanner.value = event.endReason
            }
            if (hangingUp.get()) {
                // Local hangupImmediate() is already tearing down pipelines & services safely.
                return
            }
            audioPipeline.stopImmediate()
            videoPipeline.stopImmediate()
            metricsPollJob?.cancel()
            metricsPollJob = null
            telecomManager.endTelecomCall(DisconnectCause.REMOTE)
            ScytaleCallService.stopCallService(appContext)
            _activeCall.value = null
            _incomingCall.value = null
            _metrics.value = null
            _remoteFrameReceived.value = false
            _remoteVideoSize.value =
                VideoCallPipeline.DEFAULT_SHORT_EDGE to VideoCallPipeline.DEFAULT_LONG_EDGE
            scope.launch {
                delay(150)
                refreshHistory()
            }
            return
        }

        if (!event.remoteVideoEnabled) {
            _remoteFrameReceived.value = false
        }
        _activeCall.value = event
        if (event.phase == FfiCallPhase.ACTIVE) {
            telecomManager.markCallActive()
            audioPipeline.start()
            if (event.withVideo && event.videoEnabled) {
                videoPipeline.startEncoder()
            } else if (!event.videoEnabled) {
                videoPipeline.setVideoEnabled(false)
            }
            startMetricsPolling()
        }
    }

    override fun onIncomingCall(info: FfiIncomingCallInfo) {
        _incomingCall.value = info
        telecomManager.startTelecomCall(
            callId = info.callId,
            peerAlias = info.peerAlias,
            peerId = info.peerId,
            outgoing = false,
            withVideo = info.withVideo,
            onSystemAnswer = { video -> acceptIncomingCall(info.callId, video) },
            onSystemDisconnect = { declineIncomingCall(info.callId) },
            onMuteChanged = { muted -> setAudioMuted(muted) },
        )
        ScytaleCallService.showIncomingCall(appContext, info.callId, info.peerAlias, info.withVideo)
    }

    override fun onIdentityKeyChanged(peerId: String, newSafetyNumberFormatted: String) {
        _identityAlert.value = peerId to newSafetyNumberFormatted
        scope.launch {
            runCatching { engine?.listContacts()?.let { _contacts.value = it } }
        }
    }

    override fun onDecryptedMediaFrame(frame: FfiDecryptedMediaFrame) {
        when (frame.track) {
            FfiMediaTrackKind.AUDIO -> audioPipeline.playDecryptedFrame(frame.payload)
            FfiMediaTrackKind.VIDEO -> videoPipeline.decodeRemoteFrame(
                frame.payload,
                frame.timestampMs.toLong()
            )
        }
    }

    override fun onNetworkMetrics(metrics: FfiCallNetworkMetrics) {
        _metrics.value = metrics
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        if (inForeground) {
            activeChatPeerId?.let { markChatRead(it) }
        }
    }

    fun setActiveChatPeer(peerId: String?) {
        activeChatPeerId = peerId
        if (peerId != null && appInForeground) {
            markChatRead(peerId)
        }
    }

    override fun onChatMessageReceived(message: FfiChatMessage) {
        ScytaleLog.i(TAG, "Received E2EE chat msg ${message.messageId.take(8)} from ${message.peerId.take(10)}")
        upsertLocalChatMessage(message)
        scope.launch {
            refreshChatSummaries()
            if (!message.outgoing) {
                if (ChatNotificationFormat.shouldNotify(appInForeground, activeChatPeerId, message.peerId)) {
                    val senderAlias = _contacts.value
                        .firstOrNull { it.peerId == message.peerId }
                        ?.alias
                        ?: runCatching {
                            engine?.listContacts()?.firstOrNull { it.peerId == message.peerId }?.alias
                        }.getOrNull()
                        ?: message.peerId.take(12)
                    messageNotifier.notifyIncomingMessage(
                        peerId = message.peerId,
                        senderAlias = senderAlias,
                        message = message,
                    )
                } else {
                    markChatRead(message.peerId)
                }
            }
        }
    }

    override fun onChatDeliveryUpdated(
        peerId: String,
        messageId: String,
        state: FfiChatDeliveryState,
    ) {
        val current = _chatMessagesByPeer.value[peerId] ?: return
        val updated = current.map { m ->
            if (m.messageId == messageId) m.copy(deliveryState = state) else m
        }
        _chatMessagesByPeer.value = _chatMessagesByPeer.value + (peerId to updated)
    }

    override fun onLogRecord(record: FfiLogRecord) {
        logStore.record(
            level = record.level.toLocal(),
            source = LogSource.RUST,
            tag = record.target,
            message = record.message,
            timestampMs = record.timestampMs,
        )
    }

    fun saveCustomWallpaper(uri: Uri) {
        scope.launch {
            themeStore.saveCustomWallpaper(uri)
                .onSuccess { _statusBanner.value = "Updated custom app wallpaper" }
                .onFailure { _statusBanner.value = it.message ?: "Failed to load wallpaper image" }
        }
    }

    // ---- End-to-End Encrypted P2P Chat ----

    fun loadChatMessages(peerId: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val list = eng.listChatMessages(peerId, 200u)
                _chatMessagesByPeer.value = _chatMessagesByPeer.value + (peerId to list)
            }.onFailure { ScytaleLog.w(TAG, "listChatMessages failed: ${it.message}") }
        }
    }

    fun sendChatMessage(peerId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val sent = eng.sendChatMessage(peerId, trimmed)
                upsertLocalChatMessage(sent)
                refreshChatSummaries()
            }.onFailure { err ->
                ScytaleLog.e(TAG, "sendChatMessage failed", err)
                _statusBanner.value = err.message ?: "Failed to send message"
            }
        }
    }

    fun sendChatAttachment(
        peerId: String,
        caption: String,
        fileName: String,
        mimeType: String,
        data: ByteArray,
    ) {
        if (data.isEmpty()) return
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val sent = eng.sendChatAttachment(peerId, caption.trim(), fileName, mimeType, data)
                synchronized(attachmentCache) {
                    attachmentCache[sent.messageId] = FfiChatAttachment(
                        messageId = sent.messageId,
                        fileName = fileName,
                        mimeType = mimeType,
                        sizeBytes = data.size.toULong(),
                        data = data,
                    )
                }
                upsertLocalChatMessage(sent)
                refreshChatSummaries()
            }.onFailure { err ->
                ScytaleLog.e(TAG, "sendChatAttachment failed", err)
                _statusBanner.value = err.message ?: "Failed to send attachment"
            }
        }
    }

    suspend fun loadChatAttachment(messageId: String): FfiChatAttachment? = withContext(Dispatchers.IO) {
        synchronized(attachmentCache) {
            attachmentCache[messageId]?.let { return@withContext it }
        }
        val eng = engine ?: return@withContext null
        val loaded = runCatching { eng.getChatAttachment(messageId) }.getOrNull() ?: return@withContext null
        synchronized(attachmentCache) {
            attachmentCache[messageId] = loaded
        }
        loaded
    }

    suspend fun exportAttachmentToShareUri(messageId: String): Result<Pair<Uri, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val att = loadChatAttachment(messageId)
                    ?: error("Attachment not found in encrypted vault")
                val safeName = ChatAttachmentHelpers.sanitizeFileName(att.fileName)
                val cacheDir = File(appContext.cacheDir, "attachments").apply { mkdirs() }
                val outFile = File(cacheDir, "${messageId.take(8)}_$safeName")
                FileOutputStream(outFile).use { fos -> fos.write(att.data) }
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    outFile
                )
                contentUri to att.mimeType
            }
        }

    fun retryChatMessage(peerId: String, messageId: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val updated = eng.retryChatMessage(messageId)
                upsertLocalChatMessage(updated)
                refreshChatSummaries()
            }.onFailure { err ->
                ScytaleLog.e(TAG, "retryChatMessage failed", err)
                _statusBanner.value = err.message ?: "Retry failed"
            }
        }
    }

    fun markChatRead(peerId: String) {
        messageNotifier.cancelForPeer(peerId)
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                eng.markChatRead(peerId)
                refreshChatSummaries()
            }
        }
    }

    private fun upsertLocalChatMessage(msg: FfiChatMessage) {
        val existing = _chatMessagesByPeer.value[msg.peerId].orEmpty()
        val idx = existing.indexOfFirst { it.messageId == msg.messageId }
        val next = if (idx >= 0) {
            existing.toMutableList().apply { set(idx, msg) }
        } else {
            existing + msg
        }
        _chatMessagesByPeer.value = _chatMessagesByPeer.value + (msg.peerId to next)
    }

    private fun refreshChatSummaries() {
        runCatching {
            val list = engine?.listChatSummaries().orEmpty()
            _chatSummaries.value = list.associateBy { it.peerId }
        }
    }

    // ---- Internal Helpers ----

    private fun startMetricsPolling() {
        if (metricsPollJob?.isActive == true) return
        metricsPollJob = scope.launch {
            while (isActive && _activeCall.value?.phase == FfiCallPhase.ACTIVE) {
                runCatching { engine?.currentMetrics() }
                    .getOrNull()
                    ?.let { _metrics.value = it }
                delay(1_000)
            }
        }
    }

    private fun refreshAllStateLocked(eng: ScytaleEngine) {
        _localIdentity.value = eng.getLocalIdentity()
        _contacts.value = eng.listContacts()
        _callHistory.value = eng.listCallHistory(50u)
        _networkProfiles.value = eng.listNetworkProfiles()
        _activeProfile.value = eng.getActiveNetworkProfile()
        _chatSummaries.value = runCatching { eng.listChatSummaries() }
            .getOrDefault(emptyList())
            .associateBy { it.peerId }
    }

    private fun refreshHistory() {
        runCatching {
            engine?.listCallHistory(50u)?.let { _callHistory.value = it }
        }
    }

    private fun registerConnectivityObserver() {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(
                req,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        ScytaleLog.i(TAG, "Network available -> notifying Iroh endpoint")
                        scope.launch {
                            runCatching { engine?.notifyNetworkChanged() }
                            scheduleRelayStatusFollowUp()
                        }
                    }

                    override fun onLost(network: Network) {
                        ScytaleLog.w(TAG, "Network lost -> notifying Iroh endpoint")
                        scope.launch {
                            runCatching { engine?.notifyNetworkChanged() }
                            scheduleRelayStatusFollowUp()
                        }
                    }
                }
            )
        }
    }
}

private fun ScytaleLogLevel.toFfi(): FfiLogLevel = when (this) {
    ScytaleLogLevel.OFF -> FfiLogLevel.OFF
    ScytaleLogLevel.ERROR -> FfiLogLevel.ERROR
    ScytaleLogLevel.WARN -> FfiLogLevel.WARN
    ScytaleLogLevel.INFO -> FfiLogLevel.INFO
    ScytaleLogLevel.DEBUG -> FfiLogLevel.DEBUG
    ScytaleLogLevel.TRACE -> FfiLogLevel.TRACE
}

private fun FfiLogLevel.toLocal(): ScytaleLogLevel = when (this) {
    FfiLogLevel.OFF -> ScytaleLogLevel.OFF
    FfiLogLevel.ERROR -> ScytaleLogLevel.ERROR
    FfiLogLevel.WARN -> ScytaleLogLevel.WARN
    FfiLogLevel.INFO -> ScytaleLogLevel.INFO
    FfiLogLevel.DEBUG -> ScytaleLogLevel.DEBUG
    FfiLogLevel.TRACE -> ScytaleLogLevel.TRACE
}
