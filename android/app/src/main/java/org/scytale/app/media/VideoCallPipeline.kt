package org.scytale.app.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface
import androidx.camera.core.ImageProxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Hardware-accelerated Android `MediaCodec` H.264 (`video/avc`) encoder & decoder pipeline.
 *
 * - Encodes CameraX `ImageAnalysis` YUV_420_888 frames to Annex-B H.264 NAL units, caching
 *   SPS/PPS (`BUFFER_FLAG_CODEC_CONFIG`) and prepending it to every IDR keyframe so MoQ
 *   group boundaries (`moq-lite-07`) are independently decodable after packet loss.
 * - Decodes incoming SFrame-decrypted H.264 frames directly onto a remote [Surface] (zero CPU copy).
 * - [stopImmediate] flips an [AtomicBoolean] and releases both codecs synchronously.
 */
class VideoCallPipeline(
    private val width: Int = DEFAULT_WIDTH,
    private val height: Int = DEFAULT_HEIGHT,
    private val bitrateBps: Int = DEFAULT_BITRATE_BPS,
    private val fps: Int = DEFAULT_FPS,
    private val onEncodedVideoFrame: (h264Bytes: ByteArray, timestampMs: Long, isKeyframe: Boolean) -> Unit,
) {
    companion object {
        private const val TAG = "ScytaleVideo"
        private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
        const val DEFAULT_WIDTH = 640
        const val DEFAULT_HEIGHT = 480
        const val DEFAULT_BITRATE_BPS = 900_000
        const val DEFAULT_FPS = 24
    }

    private val active = AtomicBoolean(false)
    private val videoEnabled = AtomicBoolean(true)
    private val encoderLock = Any()
    private val decoderLock = Any()

    @Volatile
    private var encoder: MediaCodec? = null

    @Volatile
    private var decoder: MediaCodec? = null

    private val cachedSpsPps = AtomicReference<ByteArray?>(null)
    private var frameCounter = 0L

    fun startEncoder(): Boolean {
        synchronized(encoderLock) {
            if (encoder != null) return true
            return try {
                val format = MediaFormat.createVideoFormat(MIME_AVC, width, height).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                }
                val codec = MediaCodec.createEncoderByType(MIME_AVC)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                encoder = codec
                active.set(true)
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start H.264 encoder", t)
                false
            }
        }
    }

    fun attachRemoteSurface(surface: Surface): Boolean {
        synchronized(decoderLock) {
            releaseDecoderLocked()
            return try {
                val format = MediaFormat.createVideoFormat(MIME_AVC, width, height)
                val codec = MediaCodec.createDecoderByType(MIME_AVC)
                codec.configure(format, surface, null, 0)
                codec.start()
                decoder = codec
                active.set(true)
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start H.264 decoder on Surface", t)
                false
            }
        }
    }

    fun detachRemoteSurface() {
        synchronized(decoderLock) {
            releaseDecoderLocked()
        }
    }

    fun setVideoEnabled(enabled: Boolean) {
        videoEnabled.set(enabled)
        if (enabled) {
            requestKeyframe()
        }
    }

    fun requestKeyframe() {
        synchronized(encoderLock) {
            val enc = encoder ?: return
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            runCatching { enc.setParameters(params) }
        }
    }

    /**
     * Feeds one CameraX [ImageProxy] (`YUV_420_888`) into the hardware H.264 encoder and
     * drains any ready encoded frames to [onEncodedVideoFrame]. Always closes [image].
     */
    fun encodeCameraFrame(image: ImageProxy) {
        try {
            if (!active.get() || !videoEnabled.get()) return
            synchronized(encoderLock) {
                val enc = encoder ?: return
                val inIdx = enc.dequeueInputBuffer(0)
                if (inIdx >= 0) {
                    val inputBuf = enc.getInputBuffer(inIdx)
                    if (inputBuf != null) {
                        inputBuf.clear()
                        val bytesWritten = copyYuv420ToBuffer(image, inputBuf, width, height)
                        val ptsUs = (frameCounter++ * 1_000_000L) / fps
                        enc.queueInputBuffer(inIdx, 0, bytesWritten, ptsUs, 0)
                    }
                }
                drainEncoderLocked(enc)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "encodeCameraFrame skipped: ${t.message}")
        } finally {
            image.close()
        }
    }

    /** Submits one SFrame-decrypted H.264 Annex-B frame to the hardware decoder [Surface]. */
    fun decodeRemoteFrame(h264Bytes: ByteArray, timestampMs: Long) {
        if (!active.get() || h264Bytes.isEmpty()) return
        synchronized(decoderLock) {
            val dec = decoder ?: return
            try {
                val inIdx = dec.dequeueInputBuffer(5_000)
                if (inIdx >= 0) {
                    val inBuf = dec.getInputBuffer(inIdx) ?: return
                    inBuf.clear()
                    val len = h264Bytes.size.coerceAtMost(inBuf.capacity())
                    inBuf.put(h264Bytes, 0, len)
                    dec.queueInputBuffer(inIdx, 0, len, timestampMs * 1_000L, 0)
                }
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val outIdx = dec.dequeueOutputBuffer(info, 0)
                    when {
                        outIdx >= 0 -> dec.releaseOutputBuffer(outIdx, true)
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        else -> Unit
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "decodeRemoteFrame skipped: ${t.message}")
            }
        }
    }

    /** Immediately stops encoder & decoder hardware without blocking on network cleanup. */
    fun stopImmediate() {
        active.set(false)
        synchronized(encoderLock) {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            encoder = null
        }
        synchronized(decoderLock) {
            releaseDecoderLocked()
        }
        cachedSpsPps.set(null)
    }

    private fun releaseDecoderLocked() {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
    }

    private fun drainEncoderLocked(enc: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = enc.dequeueOutputBuffer(info, 0)
            if (outIdx < 0) break
            try {
                val outBuf = enc.getOutputBuffer(outIdx) ?: continue
                if (info.size > 0) {
                    outBuf.position(info.offset)
                    outBuf.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    outBuf.get(data)

                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    if (isConfig) {
                        cachedSpsPps.set(data)
                    } else {
                        val payload = if (isKey) {
                            val sps = cachedSpsPps.get()
                            if (sps != null) sps + data else data
                        } else {
                            data
                        }
                        onEncodedVideoFrame(payload, info.presentationTimeUs / 1_000L, isKey)
                    }
                }
            } finally {
                enc.releaseOutputBuffer(outIdx, false)
            }
        }
    }

    /**
     * Packs CameraX `YUV_420_888` planes into tightly-packed NV12/I420 bytes matching
     * [targetWidth] x [targetHeight] (cropping safely if source dimensions exceed target).
     */
    private fun copyYuv420ToBuffer(
        image: ImageProxy,
        dst: java.nio.ByteBuffer,
        targetWidth: Int,
        targetHeight: Int,
    ): Int {
        val w = image.width.coerceAtMost(targetWidth)
        val h = image.height.coerceAtMost(targetHeight)
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val yRowStride = yPlane.rowStride
        val rowScratch = ByteArray(targetWidth)

        var total = 0
        for (row in 0 until targetHeight) {
            rowScratch.fill(0)
            if (row < h) {
                yBuf.position(row * yRowStride)
                val toRead = w.coerceAtMost(yBuf.remaining())
                yBuf.get(rowScratch, 0, toRead)
            }
            val putLen = rowScratch.size.coerceAtMost(dst.remaining())
            dst.put(rowScratch, 0, putLen)
            total += putLen
        }

        // Interleave UV (NV12) safely for COLOR_FormatYUV420Flexible
        val uvH = targetHeight / 2
        val uvW = targetWidth / 2
        val srcUvH = h / 2
        val srcUvW = w / 2
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        for (row in 0 until uvH) {
            for (col in 0 until uvW) {
                if (dst.remaining() < 2) return total
                if (row < srcUvH && col < srcUvW) {
                    val uIdx = row * uRowStride + col * uPixelStride
                    val vIdx = row * vRowStride + col * vPixelStride
                    val uByte = if (uIdx < uBuf.limit()) uBuf.get(uIdx) else 128.toByte()
                    val vByte = if (vIdx < vBuf.limit()) vBuf.get(vIdx) else 128.toByte()
                    dst.put(uByte)
                    dst.put(vByte)
                } else {
                    dst.put(128.toByte())
                    dst.put(128.toByte())
                }
                total += 2
            }
        }
        return total
    }
}
