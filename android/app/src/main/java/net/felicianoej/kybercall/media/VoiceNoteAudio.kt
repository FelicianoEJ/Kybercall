package net.felicianoej.kybercall.media

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.felicianoej.kybercall.logging.KybercallLog
import net.felicianoej.kybercall.security.KybercallSelfDestruct
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.min

data class RecordedVoiceNote(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val durationMs: Int,
)

data class VoicePlaybackState(
    val playingMessageId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
)

/**
 * Hardware-accelerated AAC-LC (`.m4a`, `audio/mp4`) voice note recorder.
 * Uses Android's built-in `MediaRecorder` (API 26–36) with mono 24 kHz / 32 kbps encoding
 * so even a 3-minute voice note stays compact (~720 KB) for Signal PQXDH encryption.
 */
class VoiceNoteRecorder(private val context: Context) {

    companion object {
        private const val TAG = "KybercallVoiceRec"
        const val MAX_DURATION_MS: Int = 180_000
        private const val MIN_DURATION_MS: Int = 400
        private const val SAMPLE_RATE_HZ: Int = 24_000
        private const val BITRATE_BPS: Int = 32_000
        private const val MAX_WAVEFORM_BARS: Int = 28
    }

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedElapsedRealtimeMs: Long = 0L
    private var meterJob: Job? = null

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _amplitudes = MutableStateFlow<List<Float>>(emptyList())
    val amplitudes: StateFlow<List<Float>> = _amplitudes.asStateFlow()

    @Synchronized
    fun start(scope: CoroutineScope, onMaxDurationReached: () -> Unit = {}): Result<Unit> = runCatching {
        cancel()
        val recDir = File(context.cacheDir, "voice_rec").apply { mkdirs() }
        val file = File(recDir, "voice_${UUID.randomUUID().toString().take(8)}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        mr.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(SAMPLE_RATE_HZ)
            setAudioEncodingBitRate(BITRATE_BPS)
            setMaxDuration(MAX_DURATION_MS)
            setOutputFile(file.absolutePath)
            prepare()
            start()
        }
        recorder = mr
        outputFile = file
        startedElapsedRealtimeMs = SystemClock.elapsedRealtime()
        _isRecording.value = true
        _elapsedMs.value = 0L
        _amplitudes.value = emptyList()

        meterJob = scope.launch(Dispatchers.Main) {
            while (isActive && _isRecording.value) {
                val elapsed = (SystemClock.elapsedRealtime() - startedElapsedRealtimeMs).coerceAtLeast(0L)
                _elapsedMs.value = elapsed
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                val normalized = (amp / 22_000f).coerceIn(0.14f, 1.0f)
                val nextBars = (_amplitudes.value + normalized).takeLast(MAX_WAVEFORM_BARS)
                _amplitudes.value = nextBars
                if (elapsed >= MAX_DURATION_MS) {
                    onMaxDurationReached()
                    break
                }
                delay(80L)
            }
        }
    }.onFailure { err ->
        KybercallLog.e(TAG, "Failed starting voice note recorder", err)
        cancel()
    }

    @Synchronized
    fun stopAndRead(): Result<RecordedVoiceNote> = runCatching {
        meterJob?.cancel()
        meterJob = null
        val elapsed = (SystemClock.elapsedRealtime() - startedElapsedRealtimeMs)
            .coerceIn(0L, MAX_DURATION_MS.toLong())
            .toInt()
        val mr = recorder
        val file = outputFile
        recorder = null
        outputFile = null
        _isRecording.value = false
        _elapsedMs.value = 0L
        _amplitudes.value = emptyList()

        if (mr == null || file == null) {
            error("Recorder is not active")
        }
        try {
            mr.stop()
        } catch (t: Throwable) {
            KybercallSelfDestruct.secureOverwriteAndDelete(file)
            throw IllegalStateException("Recording too short — hold or record a bit longer", t)
        } finally {
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }

        if (elapsed < MIN_DURATION_MS || !file.exists() || file.length() < 256L) {
            KybercallSelfDestruct.secureOverwriteAndDelete(file)
            error("Voice note too short — record at least half a second")
        }

        val bytes = file.readBytes()
        KybercallSelfDestruct.secureOverwriteAndDelete(file)
        RecordedVoiceNote(
            fileName = "voice_note_${System.currentTimeMillis()}.m4a",
            mimeType = "audio/mp4",
            bytes = bytes,
            durationMs = elapsed.coerceAtLeast(500),
        )
    }

    @Synchronized
    fun cancel() {
        meterJob?.cancel()
        meterJob = null
        recorder?.let { mr ->
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        recorder = null
        outputFile?.let { KybercallSelfDestruct.secureOverwriteAndDelete(it) }
        outputFile = null
        _isRecording.value = false
        _elapsedMs.value = 0L
        _amplitudes.value = emptyList()
    }
}

/**
 * Inline encrypted voice note player backed by Android [MediaPlayer].
 * Decrypts into a private temporary file in `cacheDir/voice_play` only during active playback
 * and immediately shreds the temp file when playback stops or finishes.
 */
class VoiceNotePlayer(private val context: Context) {

    companion object {
        private const val TAG = "KybercallVoicePlay"
    }

    private var player: MediaPlayer? = null
    private var activeTempFile: File? = null
    private var progressJob: Job? = null

    private val _state = MutableStateFlow(VoicePlaybackState())
    val state: StateFlow<VoicePlaybackState> = _state.asStateFlow()

    @Synchronized
    fun togglePlayPause(
        messageId: String,
        audioBytes: ByteArray,
        fallbackDurationMs: Int,
        scope: CoroutineScope,
    ) {
        val current = _state.value
        val existingPlayer = player
        if (current.playingMessageId == messageId && existingPlayer != null) {
            if (current.isPlaying) {
                runCatching { existingPlayer.pause() }
                _state.value = current.copy(isPlaying = false)
            } else {
                runCatching { existingPlayer.start() }
                _state.value = current.copy(isPlaying = true)
                startProgressLoop(scope, messageId)
            }
            return
        }

        stop()
        if (audioBytes.isEmpty()) return

        runCatching {
            val playDir = File(context.cacheDir, "voice_play").apply { mkdirs() }
            val tempFile = File(playDir, "play_${messageId.take(12)}.m4a")
            FileOutputStream(tempFile).use { it.write(audioBytes) }

            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tempFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    stop()
                }
                setOnErrorListener { _, _, _ ->
                    stop()
                    true
                }
                start()
            }
            val duration = mp.duration.takeIf { it > 0 } ?: fallbackDurationMs.coerceAtLeast(1000)
            player = mp
            activeTempFile = tempFile
            _state.value = VoicePlaybackState(
                playingMessageId = messageId,
                isPlaying = true,
                positionMs = 0,
                durationMs = duration,
            )
            startProgressLoop(scope, messageId)
        }.onFailure { err ->
            KybercallLog.e(TAG, "Voice playback failed", err)
            stop()
        }
    }

    @Synchronized
    fun seekTo(messageId: String, fraction: Float) {
        val current = _state.value
        val mp = player ?: return
        if (current.playingMessageId != messageId || current.durationMs <= 0) return
        val targetMs = (fraction.coerceIn(0f, 1f) * current.durationMs).toInt()
        runCatching {
            mp.seekTo(targetMs)
            _state.value = current.copy(positionMs = min(targetMs, current.durationMs))
        }
    }

    private fun startProgressLoop(scope: CoroutineScope, messageId: String) {
        progressJob?.cancel()
        progressJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val mp = player ?: break
                val st = _state.value
                if (st.playingMessageId != messageId || !st.isPlaying) break
                val pos = runCatching { mp.currentPosition }.getOrDefault(st.positionMs)
                _state.value = st.copy(positionMs = pos.coerceIn(0, st.durationMs.coerceAtLeast(1)))
                delay(120L)
            }
        }
    }

    @Synchronized
    fun stop() {
        progressJob?.cancel()
        progressJob = null
        player?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        player = null
        activeTempFile?.let { KybercallSelfDestruct.secureOverwriteAndDelete(it) }
        activeTempFile = null
        _state.value = VoicePlaybackState()
    }
}
