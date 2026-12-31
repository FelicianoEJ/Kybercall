package net.felicianoej.kybercall.telecom

import android.content.Context
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Android Jetpack `androidx.core:core-telecom` VoIP manager.
 *
 * Registers Kybercall with Android's Telecom framework, handles audio focus and cellular call
 * coexistence, and exposes reactive audio routing endpoints (Earpiece, Speaker, Bluetooth,
 * Wired Headset) switched strictly via [CallControlScope.requestEndpointChange].
 */
class KybercallTelecomManager(context: Context) {

    companion object {
        private const val TAG = "KybercallTelecom"
    }

    private val callsManager = CallsManager(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _currentEndpoint = MutableStateFlow<CallEndpointCompat?>(null)
    val currentEndpoint: StateFlow<CallEndpointCompat?> = _currentEndpoint.asStateFlow()

    private val _availableEndpoints = MutableStateFlow<List<CallEndpointCompat>>(emptyList())
    val availableEndpoints: StateFlow<List<CallEndpointCompat>> = _availableEndpoints.asStateFlow()

    private val _telecomMuted = MutableStateFlow(false)
    val telecomMuted: StateFlow<Boolean> = _telecomMuted.asStateFlow()

    @Volatile
    private var activeCallJob: Job? = null

    @Volatile
    private var activeScope: CallControlScope? = null

    @Volatile
    private var disconnectSignal: CompletableDeferred<DisconnectCause>? = null

    private val locallyEnded = java.util.concurrent.atomic.AtomicBoolean(false)

    fun registerApp() {
        runCatching {
            callsManager.registerAppWithTelecom(
                CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING
            )
        }.onFailure { err ->
            Log.w(TAG, "Telecom app registration warning (ok on headless/test devices): ${err.message}")
        }
    }

    /**
     * Registers an outgoing or incoming VoIP call with Android Core-Telecom and binds
     * audio routing & system disconnect/answer callbacks until the call ends.
     */
    fun startTelecomCall(
        callId: String,
        peerAlias: String,
        peerId: String,
        outgoing: Boolean,
        withVideo: Boolean,
        onSystemAnswer: suspend (video: Boolean) -> Unit,
        onSystemDisconnect: suspend () -> Unit,
        onMuteChanged: (Boolean) -> Unit,
    ) {
        endTelecomCall(DisconnectCause.LOCAL)
        locallyEnded.set(false)

        val attributes = CallAttributesCompat(
            displayName = peerAlias,
            address = Uri.parse("kybercall:$peerId"),
            direction = if (outgoing) {
                CallAttributesCompat.DIRECTION_OUTGOING
            } else {
                CallAttributesCompat.DIRECTION_INCOMING
            },
            callType = if (withVideo) {
                CallAttributesCompat.CALL_TYPE_VIDEO_CALL
            } else {
                CallAttributesCompat.CALL_TYPE_AUDIO_CALL
            },
            callCapabilities = CallAttributesCompat.SUPPORTS_SET_INACTIVE
        )

        val endLatch = CompletableDeferred<DisconnectCause>()
        disconnectSignal = endLatch

        activeCallJob = scope.launch {
            runCatching {
                callsManager.addCall(
                    callAttributes = attributes,
                    onAnswer = { callType ->
                        onSystemAnswer(callType == CallAttributesCompat.CALL_TYPE_VIDEO_CALL)
                    },
                    onDisconnect = { _ ->
                        if (!locallyEnded.get()) {
                            runCatching { onSystemDisconnect() }
                        }
                        endLatch.complete(DisconnectCause(DisconnectCause.LOCAL))
                    },
                    onSetActive = { },
                    onSetInactive = { },
                ) {
                    activeScope = this

                    val epJob = launch {
                        currentCallEndpoint.collect { ep ->
                            _currentEndpoint.value = ep
                        }
                    }
                    val availJob = launch {
                        availableEndpoints.collect { list ->
                            _availableEndpoints.value = list
                        }
                    }
                    val muteJob = launch {
                        var initializedMute = false
                        isMuted.collect { m ->
                            val prev = _telecomMuted.value
                            _telecomMuted.value = m
                            if (initializedMute && m != prev && !locallyEnded.get()) {
                                onMuteChanged(m)
                            }
                            initializedMute = true
                        }
                    }

                    launch {
                        try {
                            val cause = endLatch.await()
                            runCatching { disconnect(cause) }
                        } finally {
                            epJob.cancel()
                            availJob.cancel()
                            muteJob.cancel()
                            activeScope = null
                            _currentEndpoint.value = null
                            _availableEndpoints.value = emptyList()
                        }
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "Core-Telecom addCall ($callId) fallback: ${err.message}")
            }
        }
    }

    fun markCallActive() {
        val control = activeScope ?: return
        scope.launch {
            runCatching { control.setActive() }
        }
    }

    fun markIncomingAnswered(withVideo: Boolean) {
        val control = activeScope ?: return
        val callType = if (withVideo) {
            CallAttributesCompat.CALL_TYPE_VIDEO_CALL
        } else {
            CallAttributesCompat.CALL_TYPE_AUDIO_CALL
        }
        scope.launch {
            runCatching { control.answer(callType) }
        }
    }

    fun requestAudioEndpoint(endpoint: CallEndpointCompat) {
        val control = activeScope ?: return
        scope.launch {
            runCatching { control.requestEndpointChange(endpoint) }
                .onFailure { Log.w(TAG, "Endpoint switch failed: ${it.message}") }
        }
    }

    fun endTelecomCall(causeCode: Int = DisconnectCause.LOCAL) {
        locallyEnded.set(true)
        disconnectSignal?.complete(DisconnectCause(causeCode))
        disconnectSignal = null
        activeScope = null
        activeCallJob = null
    }
}

fun CallEndpointCompat.displayLabel(): String = when (type) {
    CallEndpointCompat.TYPE_EARPIECE -> "Phone Earpiece"
    CallEndpointCompat.TYPE_SPEAKER -> "Speaker"
    CallEndpointCompat.TYPE_BLUETOOTH -> name.toString().ifBlank { "Bluetooth" }
    CallEndpointCompat.TYPE_WIRED_HEADSET -> "Wired Headset"
    CallEndpointCompat.TYPE_STREAMING -> "Streaming"
    else -> name.toString().ifBlank { "Audio Device" }
}
