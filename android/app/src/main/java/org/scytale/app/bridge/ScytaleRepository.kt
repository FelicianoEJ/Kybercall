package org.scytale.app.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.telecom.DisconnectCause
import android.util.Log
import android.view.Surface
import androidx.camera.core.ImageProxy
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
import org.scytale.app.media.AudioCallPipeline
import org.scytale.app.media.VideoCallPipeline
import org.scytale.app.security.AndroidKeystoreVault
import org.scytale.app.telecom.ScytaleCallService
import org.scytale.app.telecom.ScytaleReachabilityService
import org.scytale.app.telecom.ScytaleTelecomManager
import uniffi.scytale_ffi.FfiCallLogEntry
import uniffi.scytale_ffi.FfiCallNetworkMetrics
import uniffi.scytale_ffi.FfiCallPhase
import uniffi.scytale_ffi.FfiCallStateEvent
import uniffi.scytale_ffi.FfiContactInfo
import uniffi.scytale_ffi.FfiDecryptedMediaFrame
import uniffi.scytale_ffi.FfiEndpointProbeResult
import uniffi.scytale_ffi.FfiIncomingCallInfo
import uniffi.scytale_ffi.FfiLocalIdentity
import uniffi.scytale_ffi.FfiMediaTrackKind
import uniffi.scytale_ffi.FfiNetworkProfile
import uniffi.scytale_ffi.FfiNetworkProfileEntry
import uniffi.scytale_ffi.FfiSafetyNumberInfo
import uniffi.scytale_ffi.FfiSignalingBackendKind
import uniffi.scytale_ffi.ScytaleEngine
import uniffi.scytale_ffi.ScytaleEventListener
import java.io.File
import java.util.Arrays

/**
 * Central Android lifecycle owner bridging the Rust UniFFI [ScytaleEngine], hardware-backed
 * [AndroidKeystoreVault], Jetpack Core-Telecom [ScytaleTelecomManager], foreground services,
 * and hardware [AudioCallPipeline] / [VideoCallPipeline] into reactive [StateFlow]s.
 */
class ScytaleRepository(private val appContext: Context) : ScytaleEventListener {

    companion object {
        private const val TAG = "ScytaleRepo"
        private const val VAULT_FILENAME = "scytale_vault.sqlite"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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

    private val _callHistory = MutableStateFlow<List<FfiCallLogEntry>>(emptyList())
    val callHistory: StateFlow<List<FfiCallLogEntry>> = _callHistory.asStateFlow()

    private val _networkProfiles = MutableStateFlow<List<FfiNetworkProfileEntry>>(emptyList())
    val networkProfiles: StateFlow<List<FfiNetworkProfileEntry>> = _networkProfiles.asStateFlow()

    private val _activeProfile = MutableStateFlow<FfiNetworkProfile?>(null)
    val activeProfile: StateFlow<FfiNetworkProfile?> = _activeProfile.asStateFlow()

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

    private var metricsPollJob: Job? = null

    val audioPipeline = AudioCallPipeline { frame, tsMs ->
        runCatching { engine?.sendAudioFrame(frame, tsMs.toULong()) }
    }

    val videoPipeline = VideoCallPipeline { h264, tsMs, isKey ->
        runCatching { engine?.sendVideoFrame(h264, tsMs.toULong(), isKey) }
    }

    fun initializeAsync() {
        if (_initialized.value || engine != null) return
        telecomManager.registerApp()

        scope.launch {
            var rawKey: ByteArray? = null
            try {
                _onboardingComplete.value = keystoreVault.isOnboardingComplete()
                _alwaysReachable.value = keystoreVault.isAlwaysReachableEnabled()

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
                _initialized.value = true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize ScytaleEngine", t)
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

    suspend fun saveAndApplyNetworkProfile(
        profile: FfiNetworkProfile,
        makeActive: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val eng = engine ?: error("Engine not ready")
            eng.saveAndApplyNetworkProfile(profile, makeActive)
            _networkProfiles.value = eng.listNetworkProfiles()
            _activeProfile.value = eng.getActiveNetworkProfile()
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

    suspend fun exportNetworkProfileUri(profileId: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val eng = engine ?: error("Engine not ready")
                eng.exportNetworkProfileUri(profileId)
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

    // ---- 1:1 Encrypted Voice & Video Calling ----

    fun startOutgoingCall(contact: FfiContactInfo, withVideo: Boolean) {
        scope.launch {
            val eng = engine ?: return@launch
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
                Log.e(TAG, "startCall failed", t)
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
                Log.e(TAG, "acceptCall failed", t)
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
     * and never awaits slow network/FSM cleanup.
     */
    fun hangupImmediate(callId: String = _activeCall.value?.callId.orEmpty()) {
        // 1. Kill mic & camera hardware immediately (zero async wait)
        audioPipeline.stopImmediate()
        videoPipeline.stopImmediate()
        metricsPollJob?.cancel()
        metricsPollJob = null

        // 2. Flip lock-free Rust SFrame/MoQ termination flag synchronously
        runCatching { engine?.hangupCallImmediate(callId) }

        // 3. Tear down Telecom + CallStyle foreground notification
        telecomManager.endTelecomCall(DisconnectCause.LOCAL)
        ScytaleCallService.stopCallService(appContext)

        _incomingCall.value = null
        _activeCall.value = null
        _metrics.value = null

        scope.launch { refreshHistory() }
    }

    fun setAudioMuted(muted: Boolean) {
        audioPipeline.setMuted(muted)
        runCatching { engine?.setAudioMuted(muted) }
    }

    fun setVideoEnabled(enabled: Boolean) {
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
        videoPipeline.attachRemoteSurface(surface)
    }

    fun detachRemoteVideoSurface() {
        videoPipeline.detachRemoteSurface()
    }

    fun submitCameraFrame(image: ImageProxy) {
        videoPipeline.encodeCameraFrame(image)
    }

    // ---- ScytaleEventListener (callbacks from Rust Tokio threads) ----

    override fun onCallStateChanged(event: FfiCallStateEvent) {
        if (event.phase == FfiCallPhase.IDLE) {
            audioPipeline.stopImmediate()
            videoPipeline.stopImmediate()
            metricsPollJob?.cancel()
            metricsPollJob = null
            telecomManager.endTelecomCall(DisconnectCause.REMOTE)
            ScytaleCallService.stopCallService(appContext)
            _activeCall.value = null
            _incomingCall.value = null
            _metrics.value = null
            if (!event.endReason.isNullOrBlank()) {
                _statusBanner.value = event.endReason
            }
            scope.launch { refreshHistory() }
            return
        }

        _activeCall.value = event
        if (event.phase == FfiCallPhase.ACTIVE) {
            telecomManager.markCallActive()
            audioPipeline.start()
            if (event.withVideo) {
                videoPipeline.startEncoder()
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
    }

    private fun refreshHistory() {
        runCatching {
            engine?.listCallHistory(50u)?.let { _callHistory.value = it }
        }
    }

    private fun registerConnectivityObserver() {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder().build()
        runCatching {
            cm.registerNetworkCallback(
                req,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scope.launch { runCatching { engine?.notifyNetworkChanged() } }
                    }

                    override fun onLost(network: Network) {
                        scope.launch { runCatching { engine?.notifyNetworkChanged() } }
                    }
                }
            )
        }
    }
}
