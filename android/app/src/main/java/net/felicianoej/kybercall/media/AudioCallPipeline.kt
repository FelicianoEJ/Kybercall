package net.felicianoej.kybercall.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Full-duplex Android voice pipeline wired directly to Android's hardware voice DSP
 * (`VOICE_COMMUNICATION` + `AcousticEchoCanceler` + `NoiseSuppressor` + `AutomaticGainControl`)
 * and RFC 9605 SFrame over `moq-lite-07` in Rust.
 *
 * Hardened against CVE-2026-113380 lingering microphone bugs: [stopImmediate] flips a lock-free
 * [AtomicBoolean] and stops/releases [AudioRecord] synchronously without awaiting network tasks.
 */
class AudioCallPipeline(
    private val onEncodedAudioFrame: (frame: ByteArray, timestampMs: Long) -> Unit,
) {
    companion object {
        private const val TAG = "KybercallAudio"
        const val SAMPLE_RATE_HZ = 16_000
        private const val FRAME_DURATION_MS = 20
        private const val SAMPLES_PER_FRAME = SAMPLE_RATE_HZ * FRAME_DURATION_MS / 1000 // 320 samples
        private const val PCM_BYTES_PER_FRAME = SAMPLES_PER_FRAME * 2 // 640 bytes (16-bit mono)
        const val CODEC_TAG_WB_PCM16: Byte = 0x00
    }

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val recordLock = Any()
    private val trackLock = Any()

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    private var captureThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true

        return try {
            val minRecBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(PCM_BYTES_PER_FRAME * 4)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minRecBuf
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                recorder.release()
                running.set(false)
                return false
            }

            synchronized(recordLock) {
                attachHardwareVoiceEffects(recorder.audioSessionId)
                audioRecord = recorder
            }

            val minPlayBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(PCM_BYTES_PER_FRAME * 4)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE_HZ)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minPlayBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            synchronized(trackLock) {
                audioTrack = track
                track.play()
            }
            recorder.startRecording()

            captureThread = thread(start = true, isDaemon = true, name = "kybercall-audio-tx") {
                try {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                    val pcmBuf = ByteArray(PCM_BYTES_PER_FRAME)
                    val framed = ByteArray(PCM_BYTES_PER_FRAME + 1)
                    framed[0] = CODEC_TAG_WB_PCM16

                    while (running.get() && !Thread.currentThread().isInterrupted) {
                        val read = try {
                            recorder.read(pcmBuf, 0, pcmBuf.size)
                        } catch (_: Throwable) {
                            break
                        }
                        if (read <= 0 || !running.get()) continue
                        if (muted.get()) continue

                        System.arraycopy(pcmBuf, 0, framed, 1, read)
                        val packet = if (read == PCM_BYTES_PER_FRAME) {
                            framed.copyOf()
                        } else {
                            framed.copyOf(read + 1)
                        }
                        runCatching { onEncodedAudioFrame(packet, System.currentTimeMillis()) }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Audio capture loop exited: ${t.message}")
                } finally {
                    releaseRecorderLocked(recorder)
                }
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start audio pipeline", t)
            stopImmediate()
            false
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
    }

    /** Plays back one SFrame-decrypted incoming audio frame from Rust. */
    fun playDecryptedFrame(payload: ByteArray) {
        if (!running.get() || payload.size <= 1) return
        if (payload[0] != CODEC_TAG_WB_PCM16) return
        synchronized(trackLock) {
            val track = audioTrack ?: return
            if (!running.get()) return
            try {
                track.write(payload, 1, payload.size - 1, AudioTrack.WRITE_NON_BLOCKING)
            } catch (_: Throwable) {
                // Ignore race during immediate teardown
            }
        }
    }

    /**
     * Immediately halts microphone capture and releases audio hardware without awaiting
     * any coroutine or network teardown, while preventing native `read()`/`write()` races
     * against `release()`.
     */
    fun stopImmediate() {
        running.set(false)
        muted.set(false)

        val rec = synchronized(recordLock) { audioRecord }
        // Stop hardware mic synchronously (<1ms), unblocking any active recorder.read().
        runCatching { rec?.stop() }

        val threadRef = captureThread
        captureThread = null
        threadRef?.interrupt()
        if (threadRef == null || !threadRef.isAlive) {
            releaseRecorderLocked(rec)
        }

        synchronized(trackLock) {
            val track = audioTrack
            audioTrack = null
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.release() }
        }
    }

    private fun releaseRecorderLocked(target: AudioRecord?) {
        synchronized(recordLock) {
            val rec = target ?: audioRecord
            if (rec != null && (audioRecord === rec || target === rec)) {
                if (audioRecord === rec) {
                    audioRecord = null
                }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { agc?.release() }
                aec = null
                ns = null
                agc = null
                runCatching { rec.stop() }
                runCatching { rec.release() }
            }
        }
    }

    private fun attachHardwareVoiceEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = runCatching {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (AutomaticGainControl.isAvailable()) {
            agc = runCatching {
                AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
    }
}
