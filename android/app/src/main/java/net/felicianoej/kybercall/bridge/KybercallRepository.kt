package net.felicianoej.kybercall.bridge

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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
import net.felicianoej.kybercall.logging.LogSource
import net.felicianoej.kybercall.logging.KybercallLog
import net.felicianoej.kybercall.logging.KybercallLogLevel
import net.felicianoej.kybercall.logging.KybercallLogStore
import net.felicianoej.kybercall.media.AudioCallPipeline
import net.felicianoej.kybercall.media.MediaPolicyEvaluator
import net.felicianoej.kybercall.media.KybercallMediaConfig
import net.felicianoej.kybercall.media.KybercallMediaStore
import net.felicianoej.kybercall.media.VideoCallPipeline
import net.felicianoej.kybercall.media.VideoCallSettings
import net.felicianoej.kybercall.media.VoiceNotePlayer
import net.felicianoej.kybercall.security.AndroidKeystoreVault
import net.felicianoej.kybercall.security.KybercallSecurityStore
import net.felicianoej.kybercall.security.KybercallSelfDestruct
import net.felicianoej.kybercall.security.SecurityPolicyEvaluator
import net.felicianoej.kybercall.telecom.ChatNotificationFormat
import net.felicianoej.kybercall.telecom.KybercallCallService
import net.felicianoej.kybercall.telecom.KybercallMessageNotifier
import net.felicianoej.kybercall.telecom.KybercallReachabilityService
import net.felicianoej.kybercall.telecom.KybercallTelecomManager
import net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers
import net.felicianoej.kybercall.ui.theme.KybercallThemeStore
import uniffi.kybercall_ffi.FfiCallLogEntry
import uniffi.kybercall_ffi.FfiCallNetworkMetrics
import uniffi.kybercall_ffi.FfiCallPhase
import uniffi.kybercall_ffi.FfiCallStateEvent
import uniffi.kybercall_ffi.FfiChatAttachment
import uniffi.kybercall_ffi.FfiChatDeliveryState
import uniffi.kybercall_ffi.FfiChatMessage
import uniffi.kybercall_ffi.FfiChatThreadSummary
import uniffi.kybercall_ffi.FfiContactInfo
import uniffi.kybercall_ffi.FfiDecryptedMediaFrame
import uniffi.kybercall_ffi.FfiEndpointProbeResult
import uniffi.kybercall_ffi.FfiFileTransferProgress
import uniffi.kybercall_ffi.FfiGroupChat
import uniffi.kybercall_ffi.FfiGroupMessage
import uniffi.kybercall_ffi.FfiHttpHeaderEntry
import uniffi.kybercall_ffi.FfiIncomingCallInfo
import uniffi.kybercall_ffi.FfiLocalIdentity
import uniffi.kybercall_ffi.FfiLogLevel
import uniffi.kybercall_ffi.FfiLogRecord
import uniffi.kybercall_ffi.FfiMediaTrackKind
import uniffi.kybercall_ffi.FfiNetworkProfile
import uniffi.kybercall_ffi.FfiNetworkProfileEntry
import uniffi.kybercall_ffi.FfiRelayAuthMode
import uniffi.kybercall_ffi.FfiRelayStatus
import uniffi.kybercall_ffi.FfiSafetyNumberInfo
import uniffi.kybercall_ffi.FfiSignalingBackendKind
import uniffi.kybercall_ffi.KybercallEngine
import uniffi.kybercall_ffi.KybercallEventListener
import uniffi.kybercall_ffi.setRustLogLevel
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Arrays
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Central Android lifecycle owner bridging the Rust UniFFI [KybercallEngine], hardware-backed
 * [AndroidKeystoreVault], biometric/self-destruct [KybercallSecurityStore], media/storage policy
 * [KybercallMediaStore], persistent [KybercallLogStore], Jetpack Core-Telecom [KybercallTelecomManager],
 * foreground services, encrypted 1:1 & group chats, chunked E2EE file transfers, asynchronous voice
 * notes, customizable glass theme, and hardware [AudioCallPipeline] / [VideoCallPipeline].
 */
class KybercallRepository(private val appContext: Context) : KybercallEventListener {

    companion object {
        private const val TAG = "KybercallRepo"
        private const val VAULT_FILENAME = "kybercall_vault.sqlite"
        private const val MAX_CACHED_ATTACHMENTS = 24
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hangingUp = AtomicBoolean(false)
    private val connectivityRegistered = AtomicBoolean(false)
    private val activeDownloads = Collections.synchronizedSet(HashSet<String>())

    val logStore = KybercallLogStore(appContext)
    val themeStore = KybercallThemeStore(appContext)
    val securityStore = KybercallSecurityStore(appContext)
    val mediaStore = KybercallMediaStore(appContext)
    val voicePlayer = VoiceNotePlayer(appContext)
    private val messageNotifier = KybercallMessageNotifier(appContext)

    @Volatile
    private var appInForeground: Boolean = false

    @Volatile
    private var activeChatPeerId: String? = null

    @Volatile
    private var activeGroupId: String? = null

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
        Thread(runnable, "kybercall-camera-analysis").apply { isDaemon = true }
    }

    val keystoreVault = AndroidKeystoreVault(appContext)
    val telecomManager = KybercallTelecomManager(appContext)

    @Volatile
    private var engine: KybercallEngine? = null

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError.asStateFlow()

    private val _isAppLocked = MutableStateFlow(
        SecurityPolicyEvaluator.shouldLockOnColdStart(securityStore.config.value)
    )
    val isAppLocked: StateFlow<Boolean> = _isAppLocked.asStateFlow()

    private val _isWiping = MutableStateFlow(false)
    val isWiping: StateFlow<Boolean> = _isWiping.asStateFlow()

    private val _onboardingComplete = MutableStateFlow(false)
    val onboardingComplete: StateFlow<Boolean> = _onboardingComplete.asStateFlow()

    private val _alwaysReachable = MutableStateFlow(false)
    val alwaysReachable: StateFlow<Boolean> = _alwaysReachable.asStateFlow()

    private val _localIdentity = MutableStateFlow<FfiLocalIdentity?>(null)
    val localIdentity: StateFlow<FfiLocalIdentity?> = _localIdentity.asStateFlow()

    private val _contacts = MutableStateFlow<List<FfiContactInfo>>(emptyList())
    val contacts: StateFlow<List<FfiContactInfo>> = _contacts.asStateFlow()

    private val _groups = MutableStateFlow<List<FfiGroupChat>>(emptyList())
    val groups: StateFlow<List<FfiGroupChat>> = _groups.asStateFlow()

    private val _chatSummaries = MutableStateFlow<Map<String, FfiChatThreadSummary>>(emptyMap())
    val chatSummaries: StateFlow<Map<String, FfiChatThreadSummary>> = _chatSummaries.asStateFlow()

    private val _chatMessagesByPeer = MutableStateFlow<Map<String, List<FfiChatMessage>>>(emptyMap())
    val chatMessagesByPeer: StateFlow<Map<String, List<FfiChatMessage>>> = _chatMessagesByPeer.asStateFlow()

    private val _groupMessagesById = MutableStateFlow<Map<String, List<FfiGroupMessage>>>(emptyMap())
    val groupMessagesById: StateFlow<Map<String, List<FfiGroupMessage>>> = _groupMessagesById.asStateFlow()

    private val _fileTransferProgress = MutableStateFlow<Map<String, FfiFileTransferProgress>>(emptyMap())
    val fileTransferProgress: StateFlow<Map<String, FfiFileTransferProgress>> =
        _fileTransferProgress.asStateFlow()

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

    fun updateMediaConfig(transform: (KybercallMediaConfig) -> KybercallMediaConfig) {
        val prev = mediaStore.config.value
        val next = mediaStore.update(transform)
        if (next.incomingPreference != prev.incomingPreference ||
            next.autoDownloadWifiMb != prev.autoDownloadWifiMb
        ) {
            scope.launch {
                runCatching {
                    engine?.setLocalMediaPreference(
                        preferredPhotoQuality = next.incomingPreference.wireCode.toUInt(),
                        preferredMaxInlineMb = next.autoDownloadWifiMb.toUInt(),
                        broadcastToContacts = next.incomingPreference != prev.incomingPreference,
                    )
                }
            }
        }
    }

    fun shredExportCacheNow(): Int {
        val count = mediaStore.shredExportCache(appContext)
        _statusBanner.value = if (count > 0) {
            "Shredded $count temporary export file(s)"
        } else {
            "Temporary export cache is already clean"
        }
        return count
    }

    fun updateLogConfig(enabled: Boolean, minLevel: KybercallLogLevel, maxSizeBytes: Long) {
        val updated = logStore.updateConfig(enabled, minLevel, maxSizeBytes)
        val rustLvl = if (updated.enabled) updated.minLevel.toFfi() else FfiLogLevel.OFF
        runCatching { setRustLogLevel(rustLvl) }
        KybercallLog.i(TAG, "Updated log config: enabled=${updated.enabled} level=${updated.minLevel} maxMB=${updated.maxSizeBytes / (1024 * 1024)}")
    }

    fun initializeAsync() {
        if (_initialized.value || engine != null) return
        telecomManager.registerApp()

        scope.launch {
            var rawKey: ByteArray? = null
            try {
                // Enforce inactivity dead-man self-destruct BEFORE opening any persisted vault!
                val secCfg = securityStore.config.value
                var autoWipedForInactivity = false
                if (SecurityPolicyEvaluator.shouldAutoWipeForInactivity(secCfg, System.currentTimeMillis())) {
                    performDiskAndKeystoreWipeLocked()
                    autoWipedForInactivity = true
                }

                _onboardingComplete.value = keystoreVault.isOnboardingComplete()
                _alwaysReachable.value = keystoreVault.isAlwaysReachableEnabled()
                _isAppLocked.value = _onboardingComplete.value &&
                    SecurityPolicyEvaluator.shouldLockOnColdStart(securityStore.config.value)
                if (!_isAppLocked.value && _onboardingComplete.value) {
                    securityStore.recordUnlockSuccess()
                }

                val cfg = logStore.config.value
                KybercallAndroidJni.initContext(appContext)
                runCatching {
                    setRustLogLevel(if (cfg.enabled) cfg.minLevel.toFfi() else FfiLogLevel.OFF)
                }

                rawKey = keystoreVault.getOrCreateVaultKey()
                val dbFile = File(appContext.filesDir, VAULT_FILENAME)
                val opened = KybercallEngine.open(
                    dbPath = dbFile.absolutePath,
                    vaultKey = rawKey,
                    defaultDisplayName = android.os.Build.MODEL ?: "Kybercall Android"
                )
                opened.setEventListener(this@KybercallRepository)
                engine = opened

                val mediaCfg = mediaStore.config.value
                runCatching {
                    opened.setLocalMediaPreference(
                        preferredPhotoQuality = mediaCfg.incomingPreference.wireCode.toUInt(),
                        preferredMaxInlineMb = mediaCfg.autoDownloadWifiMb.toUInt(),
                        broadcastToContacts = false,
                    )
                }

                refreshAllStateLocked(opened)
                if (connectivityRegistered.compareAndSet(false, true)) {
                    registerConnectivityObserver()
                }
                if (_alwaysReachable.value) {
                    KybercallReachabilityService.start(
                        appContext,
                        _activeProfile.value?.name ?: "Zero-Server (LAN & Direct)"
                    )
                }
                if (autoWipedForInactivity) {
                    _statusBanner.value = "Vault self-destructed after inactivity limit"
                }
                KybercallLog.i(TAG, "KybercallEngine initialized successfully")
                _initialized.value = true
                launch { runCatching { opened.flushPendingDeliveries() } }
            } catch (t: Throwable) {
                KybercallLog.e(TAG, "Failed to initialize KybercallEngine", t)
                _initError.value = t.message ?: "Failed to unlock encrypted Kybercall vault"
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
                    KybercallReachabilityService.start(
                        appContext,
                        _activeProfile.value?.name ?: "Zero-Server (LAN & Direct)"
                    )
                } else {
                    KybercallReachabilityService.stop(appContext)
                }
            }.onFailure { _statusBanner.value = it.message }
        }
    }

    fun setAlwaysReachable(enabled: Boolean) {
        scope.launch {
            keystoreVault.setAlwaysReachableEnabled(enabled)
            _alwaysReachable.value = enabled
            if (enabled) {
                KybercallReachabilityService.start(
                    appContext,
                    _activeProfile.value?.name ?: "Zero-Server (LAN & Direct)"
                )
            } else {
                KybercallReachabilityService.stop(appContext)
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
                KybercallReachabilityService.start(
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
                    KybercallReachabilityService.start(appContext, active.name)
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
            KybercallLog.i(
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
                KybercallCallService.showOngoingCall(appContext, callId, contact.alias, withVideo)
            } catch (t: Throwable) {
                KybercallLog.e(TAG, "startCall failed", t)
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
                KybercallCallService.showOngoingCall(
                    appContext,
                    callId,
                    pending?.peerAlias ?: "Encrypted Peer",
                    withVideo
                )
            } catch (t: Throwable) {
                KybercallLog.e(TAG, "acceptCall failed", t)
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
        KybercallCallService.stopCallService(appContext)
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
            KybercallCallService.stopCallService(appContext)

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

    // ---- KybercallEventListener (callbacks from Rust Tokio threads) ----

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
            KybercallCallService.stopCallService(appContext)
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
        KybercallCallService.showIncomingCall(appContext, info.callId, info.peerAlias, info.withVideo)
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

    // ---- Biometric Vault Lock & Complete Self-Destruct Wipe ----

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        val now = System.currentTimeMillis()
        if (!inForeground) {
            securityStore.recordBackgrounded(now)
            if (mediaStore.config.value.autoClearExportCache) {
                scope.launch { runCatching { mediaStore.shredExportCache(appContext) } }
            }
            val cfg = securityStore.config.value
            if (_onboardingComplete.value && cfg.biometricLockEnabled && cfg.autoLockTimeoutSeconds <= 0) {
                _isAppLocked.value = true
            }
            return
        }

        val cfg = securityStore.config.value
        if (SecurityPolicyEvaluator.shouldAutoWipeForInactivity(cfg, now)) {
            executeSelfDestructWipe("inactivity")
            return
        }
        if (_onboardingComplete.value && SecurityPolicyEvaluator.shouldLockOnResume(cfg, now)) {
            _isAppLocked.value = true
            return
        }
        if (!_isAppLocked.value && _onboardingComplete.value) {
            securityStore.recordUnlockSuccess(now)
            activeChatPeerId?.let { markChatRead(it) }
            activeGroupId?.let { markGroupRead(it) }
            scope.launch { runCatching { engine?.flushPendingDeliveries() } }
        }
    }

    fun lockNow() {
        if (mediaStore.config.value.autoClearExportCache) {
            scope.launch { runCatching { mediaStore.shredExportCache(appContext) } }
        }
        if (securityStore.config.value.biometricLockEnabled) {
            _isAppLocked.value = true
        }
    }

    fun unlockApp() {
        securityStore.recordUnlockSuccess()
        _isAppLocked.value = false
        activeChatPeerId?.let { markChatRead(it) }
        activeGroupId?.let { markGroupRead(it) }
        scope.launch { runCatching { engine?.flushPendingDeliveries() } }
    }

    fun recordFailedUnlock() {
        val triggeredWipe = securityStore.recordUnlockFailure()
        if (triggeredWipe) {
            executeSelfDestructWipe("failed_attempts")
        }
    }

    /**
     * Irreversible Panic / Self-Destruct Wipe:
     * Tears down active calls/audio/services, shuts down Rust Iroh + SQLCipher handles,
     * shreds the encrypted database (`-wal`/`-shm`/`-journal`), encrypted `e2ee_blobs/`,
     * attachments, voice recordings, wallpapers, and logs with 2-pass random+zero overwrite,
     * permanently deletes the hardware AES-256-GCM StrongBox/TEE master key from `AndroidKeyStore`,
     * clears all preferences, and re-bootstraps a brand-new blank identity ready for fresh onboarding.
     */
    fun executeSelfDestructWipe(reason: String = "manual") {
        if (!_isWiping.compareAndSet(false, true)) return
        scope.launch {
            var rawKey: ByteArray? = null
            try {
                // 1. Kill active calls, playback, foreground services & notifications
                hangupImmediate()
                voicePlayer.stop()
                KybercallCallService.stopCallService(appContext)
                KybercallReachabilityService.stop(appContext)
                messageNotifier.cancelAll()

                // 2. Gracefully shut down live Iroh endpoint & release SQLCipher file descriptors
                val prevEngine = engine
                engine = null
                runCatching { prevEngine?.shutdown() }

                // 3. Clear in-memory caches and UI state immediately
                synchronized(attachmentCache) { attachmentCache.clear() }
                activeDownloads.clear()
                _fileTransferProgress.value = emptyMap()
                _contacts.value = emptyList()
                _groups.value = emptyList()
                _chatSummaries.value = emptyMap()
                _chatMessagesByPeer.value = emptyMap()
                _groupMessagesById.value = emptyMap()
                _callHistory.value = emptyList()
                _networkProfiles.value = emptyList()
                _activeProfile.value = null
                _relayStatuses.value = emptyList()
                _localIdentity.value = null
                _identityAlert.value = null
                _alwaysReachable.value = false
                _onboardingComplete.value = false
                _isAppLocked.value = false
                activeChatPeerId = null
                activeGroupId = null

                // 4. Forensically shred disk files and destroy hardware AndroidKeyStore KEK
                performDiskAndKeystoreWipeLocked()

                // 5. Re-initialize a brand-new empty cryptographic identity & vault
                rawKey = keystoreVault.getOrCreateVaultKey()
                val dbFile = File(appContext.filesDir, VAULT_FILENAME)
                val fresh = KybercallEngine.open(
                    dbPath = dbFile.absolutePath,
                    vaultKey = rawKey,
                    defaultDisplayName = android.os.Build.MODEL ?: "Kybercall Android"
                )
                fresh.setEventListener(this@KybercallRepository)
                engine = fresh
                refreshAllStateLocked(fresh)
                _initialized.value = true
                _initError.value = null
                _statusBanner.value = when (reason) {
                    "failed_attempts" -> "Self-destruct completed after failed unlock limit"
                    "inactivity" -> "Self-destruct completed after inactivity limit"
                    else -> "Self-destruct wipe completed — all keys and data destroyed"
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Self-destruct wipe encountered an error", t)
                _initError.value = t.message ?: "Wipe finished with restart required"
            } finally {
                rawKey?.let { Arrays.fill(it, 0.toByte()) }
                _isWiping.value = false
            }
        }
    }

    private suspend fun performDiskAndKeystoreWipeLocked() {
        val filesDir = appContext.filesDir
        val cacheDir = appContext.cacheDir
        listOf(
            File(filesDir, VAULT_FILENAME),
            File(filesDir, "$VAULT_FILENAME-wal"),
            File(filesDir, "$VAULT_FILENAME-shm"),
            File(filesDir, "$VAULT_FILENAME-journal"),
        ).forEach { KybercallSelfDestruct.secureOverwriteAndDelete(it) }

        KybercallSelfDestruct.wipeDirectoryContents(File(filesDir, "e2ee_blobs"))
        KybercallSelfDestruct.wipeDirectoryContents(File(cacheDir, "attachments"))
        KybercallSelfDestruct.wipeDirectoryContents(File(cacheDir, "staging"))
        KybercallSelfDestruct.wipeDirectoryContents(File(cacheDir, "voice_rec"))
        KybercallSelfDestruct.wipeDirectoryContents(File(cacheDir, "voice_play"))
        KybercallSelfDestruct.wipeDirectoryContents(File(filesDir, "theme"))
        KybercallSelfDestruct.wipeDirectoryContents(File(filesDir, "logs"))

        keystoreVault.destroyAllKeysAndMetadata()
        themeStore.resetDefaults()
        mediaStore.resetAndClear()
        logStore.clearLogs()
        securityStore.resetAfterWipe()
    }

    fun setActiveChatPeer(peerId: String?) {
        activeChatPeerId = peerId
        if (peerId != null && appInForeground && !_isAppLocked.value) {
            markChatRead(peerId)
        }
    }

    fun setActiveGroup(groupId: String?) {
        activeGroupId = groupId
        if (groupId != null && appInForeground && !_isAppLocked.value) {
            markGroupRead(groupId)
        }
    }

    private fun isOnUnmeteredWifi(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun maybeAutoDownloadOffer(transferId: String?, status: String?, sizeBytes: Long?) {
        if (transferId.isNullOrBlank() || status != "offered") return
        val size = sizeBytes ?: return
        val shouldPull = MediaPolicyEvaluator.shouldAutoDownload(
            fileSizeBytes = size,
            isUnmeteredWifi = isOnUnmeteredWifi(),
            config = mediaStore.config.value,
        )
        if (shouldPull) {
            downloadFileTransfer(transferId)
        }
    }

    override fun onChatMessageReceived(message: FfiChatMessage) {
        KybercallLog.i(TAG, "Received E2EE chat msg ${message.messageId.take(8)} from ${message.peerId.take(10)}")
        upsertLocalChatMessage(message)
        if (!message.outgoing) {
            maybeAutoDownloadOffer(
                transferId = message.fileTransferId,
                status = message.fileTransferStatus,
                sizeBytes = message.attachmentSize?.toLong(),
            )
        }
        scope.launch {
            refreshChatSummaries()
            if (!message.outgoing) {
                val notify = _isAppLocked.value ||
                    ChatNotificationFormat.shouldNotify(appInForeground, activeChatPeerId, message.peerId)
                if (notify) {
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

    override fun onGroupUpdated(group: FfiGroupChat) {
        upsertLocalGroup(group)
    }

    override fun onGroupMessageReceived(message: FfiGroupMessage) {
        KybercallLog.i(TAG, "Received E2EE group msg ${message.messageId.take(8)} in ${message.groupId.take(10)}")
        upsertLocalGroupMessage(message)
        if (!message.outgoing) {
            maybeAutoDownloadOffer(
                transferId = message.fileTransferId,
                status = message.fileTransferStatus,
                sizeBytes = message.attachmentSize?.toLong(),
            )
        }
        scope.launch {
            refreshGroups()
            if (!message.outgoing) {
                val notify = _isAppLocked.value ||
                    ChatNotificationFormat.shouldNotify(appInForeground, activeGroupId, message.groupId)
                if (notify) {
                    val groupName = _groups.value
                        .firstOrNull { it.groupId == message.groupId }
                        ?.name
                        ?: "Encrypted Group"
                    messageNotifier.notifyIncomingGroupMessage(
                        groupId = message.groupId,
                        groupName = groupName,
                        message = message,
                    )
                } else {
                    markGroupRead(message.groupId)
                }
            }
        }
    }

    override fun onGroupDeliveryUpdated(
        groupId: String,
        messageId: String,
        state: FfiChatDeliveryState,
    ) {
        val current = _groupMessagesById.value[groupId] ?: return
        val updated = current.map { m ->
            if (m.messageId == messageId) m.copy(deliveryState = state) else m
        }
        _groupMessagesById.value = _groupMessagesById.value + (groupId to updated)
    }

    override fun onFileTransferProgress(progress: FfiFileTransferProgress) {
        _fileTransferProgress.value = _fileTransferProgress.value + (progress.transferId to progress)
        val gid = progress.groupId
        if (!gid.isNullOrBlank()) {
            val current = _groupMessagesById.value[gid]
            if (current != null) {
                val updated = current.map { m ->
                    if (m.messageId == progress.messageId) {
                        m.copy(fileTransferStatus = progress.status)
                    } else {
                        m
                    }
                }
                _groupMessagesById.value = _groupMessagesById.value + (gid to updated)
            }
        } else {
            val current = _chatMessagesByPeer.value[progress.peerId]
            if (current != null) {
                val updated = current.map { m ->
                    if (m.messageId == progress.messageId) {
                        m.copy(fileTransferStatus = progress.status)
                    } else {
                        m
                    }
                }
                _chatMessagesByPeer.value = _chatMessagesByPeer.value + (progress.peerId to updated)
            }
        }
    }

    override fun onPeerMediaPreferenceChanged(peerId: String, preferredPhotoQuality: UInt) {
        _contacts.value = _contacts.value.map { c ->
            if (c.peerId == peerId) c.copy(preferredPhotoQuality = preferredPhotoQuality) else c
        }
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

    // ---- End-to-End Encrypted 1:1 P2P Chat & Voice Notes ----

    fun loadChatMessages(peerId: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val list = eng.listChatMessages(peerId, 200u)
                _chatMessagesByPeer.value = _chatMessagesByPeer.value + (peerId to list)
            }.onFailure { KybercallLog.w(TAG, "listChatMessages failed: ${it.message}") }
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
                KybercallLog.e(TAG, "sendChatMessage failed", err)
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
        voiceDurationMs: Int? = null,
    ) {
        if (data.isEmpty()) return
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val durUInt = voiceDurationMs?.takeIf { it > 0 }?.toUInt()
                val sent = eng.sendChatAttachment(peerId, caption.trim(), fileName, mimeType, data, durUInt)
                synchronized(attachmentCache) {
                    attachmentCache[sent.messageId] = FfiChatAttachment(
                        messageId = sent.messageId,
                        fileName = fileName,
                        mimeType = mimeType,
                        sizeBytes = data.size.toULong(),
                        voiceDurationMs = durUInt,
                        data = data,
                    )
                }
                upsertLocalChatMessage(sent)
                refreshChatSummaries()
            }.onFailure { err ->
                KybercallLog.e(TAG, "sendChatAttachment failed", err)
                _statusBanner.value = err.message ?: "Failed to send attachment"
            }
        }
    }

    fun sendChatFileFromPath(
        peerId: String,
        caption: String,
        fileName: String,
        mimeType: String,
        stagedFilePath: String,
        previewJpeg: ByteArray? = null,
        voiceDurationMs: Int? = null,
        forceChunked: Boolean = false,
    ) {
        scope.launch {
            val eng = engine ?: return@launch
            val stagedFile = File(stagedFilePath)
            try {
                val durUInt = voiceDurationMs?.takeIf { it > 0 }?.toUInt()
                val sent = eng.sendChatFileFromPath(
                    peerId = peerId,
                    captionUtf8 = caption.trim(),
                    fileName = fileName,
                    mimeType = mimeType,
                    sourcePath = stagedFilePath,
                    voiceDurationMs = durUInt,
                    previewJpeg = previewJpeg,
                    forceChunked = forceChunked,
                )
                upsertLocalChatMessage(sent)
                refreshChatSummaries()
            } catch (err: Throwable) {
                KybercallLog.e(TAG, "sendChatFileFromPath failed", err)
                _statusBanner.value = err.message ?: "Failed to send encrypted file"
            } finally {
                runCatching { KybercallSelfDestruct.secureOverwriteAndDelete(stagedFile) }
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
        exportMessageAttachmentStreaming(messageId, isGroup = false)

    fun downloadFileTransfer(transferId: String) {
        if (!activeDownloads.add(transferId)) return
        scope.launch {
            val eng = engine
            if (eng == null) {
                activeDownloads.remove(transferId)
                return@launch
            }
            try {
                eng.downloadFileTransfer(transferId)
            } catch (err: Throwable) {
                KybercallLog.w(TAG, "downloadFileTransfer($transferId) failed: ${err.message}")
                _statusBanner.value = err.message ?: "Download failed — tap to retry when sender is online"
            } finally {
                activeDownloads.remove(transferId)
            }
        }
    }

    suspend fun saveAttachmentToDevice(messageId: String, isGroup: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not initialized")
                val cacheDir = File(appContext.cacheDir, "staging").apply { mkdirs() }
                val tmpFile = File(cacheDir, "save_${messageId.take(10)}_${System.nanoTime()}.tmp")
                try {
                    val meta = eng.decryptMessageAttachmentToFile(messageId, isGroup, tmpFile.absolutePath)
                    val safeName = ChatAttachmentHelpers.sanitizeFileName(meta.fileName)
                    val isImage = ChatAttachmentHelpers.isImageMime(meta.mimeType)
                    val destLabel = writeDecryptedFileToPublicStorage(tmpFile, safeName, meta.mimeType, isImage)
                    _statusBanner.value = "Saved to $destLabel"
                    destLabel
                } finally {
                    runCatching { KybercallSelfDestruct.secureOverwriteAndDelete(tmpFile) }
                }
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Failed to save file to device"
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
                KybercallLog.e(TAG, "retryChatMessage failed", err)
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

    // ---- Serverless E2EE Group Chat ----

    fun createGroup(name: String, memberPeerIds: List<String>, onCreated: (FfiGroupChat) -> Unit = {}) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val group = eng.createGroup(name.trim(), memberPeerIds)
                upsertLocalGroup(group)
                withContext(Dispatchers.Main) { onCreated(group) }
            }.onFailure { err ->
                KybercallLog.e(TAG, "createGroup failed", err)
                _statusBanner.value = err.message ?: "Failed to create group"
            }
        }
    }

    fun renameGroup(groupId: String, newName: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val updated = eng.renameGroup(groupId, newName.trim())
                upsertLocalGroup(updated)
                _statusBanner.value = "Group renamed to ${updated.name}"
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Failed to rename group"
            }
        }
    }

    fun addGroupMember(groupId: String, peerId: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val updated = eng.addGroupMember(groupId, peerId)
                upsertLocalGroup(updated)
                _statusBanner.value = "Member added to ${updated.name}"
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Failed to add member"
            }
        }
    }

    fun leaveGroup(groupId: String, onLeft: () -> Unit = {}) {
        messageNotifier.cancelForGroup(groupId)
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                eng.leaveGroup(groupId)
                _groups.value = _groups.value.filterNot { it.groupId == groupId }
                _groupMessagesById.value = _groupMessagesById.value - groupId
                withContext(Dispatchers.Main) { onLeft() }
                _statusBanner.value = "Left encrypted group"
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Failed to leave group"
            }
        }
    }

    fun loadGroupMessages(groupId: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val list = eng.listGroupMessages(groupId, 200u)
                _groupMessagesById.value = _groupMessagesById.value + (groupId to list)
            }.onFailure { KybercallLog.w(TAG, "listGroupMessages failed: ${it.message}") }
        }
    }

    fun sendGroupMessage(groupId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val sent = eng.sendGroupMessage(groupId, trimmed)
                upsertLocalGroupMessage(sent)
                refreshGroups()
            }.onFailure { err ->
                KybercallLog.e(TAG, "sendGroupMessage failed", err)
                _statusBanner.value = err.message ?: "Failed to send group message"
            }
        }
    }

    fun sendGroupAttachment(
        groupId: String,
        caption: String,
        fileName: String,
        mimeType: String,
        data: ByteArray,
        voiceDurationMs: Int? = null,
    ) {
        if (data.isEmpty()) return
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val durUInt = voiceDurationMs?.takeIf { it > 0 }?.toUInt()
                val sent = eng.sendGroupAttachment(groupId, caption.trim(), fileName, mimeType, data, durUInt)
                synchronized(attachmentCache) {
                    attachmentCache[sent.messageId] = FfiChatAttachment(
                        messageId = sent.messageId,
                        fileName = fileName,
                        mimeType = mimeType,
                        sizeBytes = data.size.toULong(),
                        voiceDurationMs = durUInt,
                        data = data,
                    )
                }
                upsertLocalGroupMessage(sent)
                refreshGroups()
            }.onFailure { err ->
                KybercallLog.e(TAG, "sendGroupAttachment failed", err)
                _statusBanner.value = err.message ?: "Failed to send group attachment"
            }
        }
    }

    fun sendGroupFileFromPath(
        groupId: String,
        caption: String,
        fileName: String,
        mimeType: String,
        stagedFilePath: String,
        previewJpeg: ByteArray? = null,
        voiceDurationMs: Int? = null,
        forceChunked: Boolean = false,
    ) {
        scope.launch {
            val eng = engine ?: return@launch
            val stagedFile = File(stagedFilePath)
            try {
                val durUInt = voiceDurationMs?.takeIf { it > 0 }?.toUInt()
                val sent = eng.sendGroupFileFromPath(
                    groupId = groupId,
                    captionUtf8 = caption.trim(),
                    fileName = fileName,
                    mimeType = mimeType,
                    sourcePath = stagedFilePath,
                    voiceDurationMs = durUInt,
                    previewJpeg = previewJpeg,
                    forceChunked = forceChunked,
                )
                upsertLocalGroupMessage(sent)
                refreshGroups()
            } catch (err: Throwable) {
                KybercallLog.e(TAG, "sendGroupFileFromPath failed", err)
                _statusBanner.value = err.message ?: "Failed to send encrypted group file"
            } finally {
                runCatching { KybercallSelfDestruct.secureOverwriteAndDelete(stagedFile) }
            }
        }
    }

    suspend fun loadGroupAttachment(messageId: String): FfiChatAttachment? = withContext(Dispatchers.IO) {
        synchronized(attachmentCache) {
            attachmentCache[messageId]?.let { return@withContext it }
        }
        val eng = engine ?: return@withContext null
        val loaded = runCatching { eng.getGroupAttachment(messageId) }.getOrNull() ?: return@withContext null
        synchronized(attachmentCache) {
            attachmentCache[messageId] = loaded
        }
        loaded
    }

    suspend fun exportGroupAttachmentToShareUri(messageId: String): Result<Pair<Uri, String>> =
        exportMessageAttachmentStreaming(messageId, isGroup = true)

    fun retryGroupMessage(groupId: String, messageId: String) {
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                val updated = eng.retryGroupMessage(messageId)
                upsertLocalGroupMessage(updated)
                refreshGroups()
            }.onFailure { err ->
                KybercallLog.e(TAG, "retryGroupMessage failed", err)
                _statusBanner.value = err.message ?: "Group retry failed"
            }
        }
    }

    fun markGroupRead(groupId: String) {
        messageNotifier.cancelForGroup(groupId)
        scope.launch {
            val eng = engine ?: return@launch
            runCatching {
                eng.markGroupRead(groupId)
                refreshGroups()
            }
        }
    }

    private suspend fun exportMessageAttachmentStreaming(
        messageId: String,
        isGroup: Boolean,
    ): Result<Pair<Uri, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val eng = engine ?: error("Engine not initialized")
            val cacheDir = File(appContext.cacheDir, "attachments").apply { mkdirs() }
            val tempOut = File(cacheDir, "${messageId.take(8)}_export.tmp")
            val meta = eng.decryptMessageAttachmentToFile(messageId, isGroup, tempOut.absolutePath)
            val safeName = ChatAttachmentHelpers.sanitizeFileName(meta.fileName)
            val finalFile = File(cacheDir, "${messageId.take(8)}_$safeName")
            if (finalFile.exists()) finalFile.delete()
            if (!tempOut.renameTo(finalFile)) {
                FileInputStream(tempOut).use { input ->
                    FileOutputStream(finalFile).use { output -> input.copyTo(output, 64 * 1024) }
                }
                KybercallSelfDestruct.secureOverwriteAndDelete(tempOut)
            }
            val contentUri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                finalFile
            )
            contentUri to meta.mimeType
        }
    }

    private fun writeDecryptedFileToPublicStorage(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        isImage: Boolean,
    ): String {
        val resolver = appContext.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (isImage) {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            val relDir = if (isImage) {
                "${Environment.DIRECTORY_PICTURES}/Kybercall"
            } else {
                "${Environment.DIRECTORY_DOWNLOADS}/Kybercall"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values)
                ?: error("Unable to create MediaStore destination")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { inp -> inp.copyTo(out, 64 * 1024) }
                } ?: error("Unable to open MediaStore output stream")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            return "$relDir/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val baseDir = appContext.getExternalFilesDir(
                if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
            ) ?: appContext.filesDir
            val kybercallDir = File(baseDir, "Kybercall").apply { mkdirs() }
            val dest = File(kybercallDir, fileName)
            FileInputStream(sourceFile).use { inp ->
                FileOutputStream(dest).use { out -> inp.copyTo(out, 64 * 1024) }
            }
            return dest.absolutePath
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

    private fun upsertLocalGroup(group: FfiGroupChat) {
        val next = (_groups.value.filterNot { it.groupId == group.groupId } + group)
            .sortedByDescending { maxOf(it.lastMessageAtMs, it.updatedAtMs) }
        _groups.value = next
    }

    private fun upsertLocalGroupMessage(msg: FfiGroupMessage) {
        val existing = _groupMessagesById.value[msg.groupId].orEmpty()
        val idx = existing.indexOfFirst { it.messageId == msg.messageId }
        val next = if (idx >= 0) {
            existing.toMutableList().apply { set(idx, msg) }
        } else {
            existing + msg
        }
        _groupMessagesById.value = _groupMessagesById.value + (msg.groupId to next)
    }

    private fun refreshChatSummaries() {
        runCatching {
            val list = engine?.listChatSummaries().orEmpty()
            _chatSummaries.value = list.associateBy { it.peerId }
        }
    }

    private fun refreshGroups() {
        runCatching {
            engine?.listGroups()?.let { _groups.value = it }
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

    private fun refreshAllStateLocked(eng: KybercallEngine) {
        _localIdentity.value = eng.getLocalIdentity()
        _contacts.value = eng.listContacts()
        _groups.value = runCatching { eng.listGroups() }.getOrDefault(emptyList())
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
                        KybercallLog.i(TAG, "Network available -> notifying Iroh endpoint")
                        scope.launch {
                            runCatching { engine?.notifyNetworkChanged() }
                            scheduleRelayStatusFollowUp()
                        }
                    }

                    override fun onLost(network: Network) {
                        KybercallLog.w(TAG, "Network lost -> notifying Iroh endpoint")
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

private fun KybercallLogLevel.toFfi(): FfiLogLevel = when (this) {
    KybercallLogLevel.OFF -> FfiLogLevel.OFF
    KybercallLogLevel.ERROR -> FfiLogLevel.ERROR
    KybercallLogLevel.WARN -> FfiLogLevel.WARN
    KybercallLogLevel.INFO -> FfiLogLevel.INFO
    KybercallLogLevel.DEBUG -> FfiLogLevel.DEBUG
    KybercallLogLevel.TRACE -> FfiLogLevel.TRACE
}

private fun FfiLogLevel.toLocal(): KybercallLogLevel = when (this) {
    FfiLogLevel.OFF -> KybercallLogLevel.OFF
    FfiLogLevel.ERROR -> KybercallLogLevel.ERROR
    FfiLogLevel.WARN -> KybercallLogLevel.WARN
    FfiLogLevel.INFO -> KybercallLogLevel.INFO
    FfiLogLevel.DEBUG -> KybercallLogLevel.DEBUG
    FfiLogLevel.TRACE -> KybercallLogLevel.TRACE
}
