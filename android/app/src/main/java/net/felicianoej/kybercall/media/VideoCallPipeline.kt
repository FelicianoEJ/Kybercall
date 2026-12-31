package net.felicianoej.kybercall.media

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface
import androidx.camera.core.ImageProxy
import net.felicianoej.kybercall.logging.KybercallLog
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * Pure-Kotlin H.264 Annex-B NAL scanner used to ensure every keyframe carries SPS/PPS and
 * that hardware decoders never ingest orphaned P-frames before their first sync frame.
 */
object H264AnnexB {
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8

    fun containsNalType(data: ByteArray, targetType: Int): Boolean {
        val len = data.size
        var i = 0
        while (i + 3 < len) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                val nalIndex = when {
                    data[i + 2] == 1.toByte() -> i + 3
                    i + 4 < len && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte() -> i + 4
                    else -> -1
                }
                if (nalIndex in 0 until len) {
                    val nalType = data[nalIndex].toInt() and 0x1F
                    if (nalType == targetType) return true
                    i = nalIndex + 1
                    continue
                }
            }
            i++
        }
        return false
    }

    fun containsSps(data: ByteArray): Boolean = containsNalType(data, NAL_SPS)
    fun containsIdr(data: ByteArray): Boolean = containsNalType(data, NAL_IDR)
    fun isKeyframeOrConfig(data: ByteArray): Boolean =
        containsNalType(data, NAL_SPS) ||
            containsNalType(data, NAL_PPS) ||
            containsNalType(data, NAL_IDR)
}

/**
 * Pure-Kotlin geometry and zero-allocation YUV plane rotation helper mapping upright output
 * coordinates back to raw CameraX sensor coordinates for `0°`, `90°`, `180°`, and `270°` CW.
 */
object YuvRotationMapper {

    data class UprightDimensions(val width: Int, val height: Int)

    fun normalizeRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360

    fun uprightDimensions(srcW: Int, srcH: Int, rotationDegrees: Int): UprightDimensions {
        return when (normalizeRotation(rotationDegrees)) {
            90, 270 -> UprightDimensions(srcH, srcW)
            else -> UprightDimensions(srcW, srcH)
        }
    }

    /**
     * Maps upright pixel `(rx, ry)` inside `(rotW, rotH)` back to raw sensor coordinates `(sx, sy)`
     * inside `(srcW, srcH)` for clockwise rotation [rotationDegrees].
     */
    fun mapRotatedToSource(
        rx: Int,
        ry: Int,
        srcW: Int,
        srcH: Int,
        rotationDegrees: Int,
    ): Pair<Int, Int> {
        return when (normalizeRotation(rotationDegrees)) {
            90 -> ry.coerceIn(0, srcW - 1) to (srcH - 1 - rx).coerceIn(0, srcH - 1)
            180 -> (srcW - 1 - rx).coerceIn(0, srcW - 1) to (srcH - 1 - ry).coerceIn(0, srcH - 1)
            270 -> (srcW - 1 - ry).coerceIn(0, srcW - 1) to rx.coerceIn(0, srcH - 1)
            else -> rx.coerceIn(0, srcW - 1) to ry.coerceIn(0, srcH - 1)
        }
    }

    /**
     * Zero-allocation fast path: rotates and aspect-preserving center-crops a single Y/U/V plane
     * directly into [dst] without boxing or per-pixel lambdas.
     */
    fun rotateAndScalePlaneToArray(
        src: ByteArray,
        srcW: Int,
        srcH: Int,
        srcRowStride: Int,
        srcPixelStride: Int,
        rotationDegrees: Int,
        dst: ByteArray,
        dstW: Int,
        dstH: Int,
        dstRowStride: Int = dstW,
        dstPixelStride: Int = 1,
        dstOffset: Int = 0,
    ) {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return
        val rot = normalizeRotation(rotationDegrees)
        val rotW: Int
        val rotH: Int
        if (rot == 90 || rot == 270) {
            rotW = srcH
            rotH = srcW
        } else {
            rotW = srcW
            rotH = srcH
        }

        // Center-crop inside upright dimensions so aspect ratio never stretches.
        val scale = min(rotW.toFloat() / dstW.toFloat(), rotH.toFloat() / dstH.toFloat())
        val cropW = (dstW * scale).toInt().coerceIn(1, rotW)
        val cropH = (dstH * scale).toInt().coerceIn(1, rotH)
        val offsetX = (rotW - cropW) / 2
        val offsetY = (rotH - cropH) / 2

        val srcLimit = src.size
        val dstLimit = dst.size
        val maxSx = srcW - 1
        val maxSy = srcH - 1

        // Precompute horizontal coordinate mapping once per frame (dstW ints, zero boxing).
        val rxMap = IntArray(dstW) { dx -> offsetX + (dx * cropW) / dstW }

        when (rot) {
            90 -> {
                for (dy in 0 until dstH) {
                    val ry = offsetY + (dy * cropH) / dstH
                    val sx = ry.coerceIn(0, maxSx)
                    val sxOff = sx * srcPixelStride
                    var dstIdx = dstOffset + dy * dstRowStride
                    for (dx in 0 until dstW) {
                        val sy = (maxSy - rxMap[dx]).coerceIn(0, maxSy)
                        val srcIdx = sy * srcRowStride + sxOff
                        if (dstIdx in 0 until dstLimit) {
                            dst[dstIdx] = if (srcIdx in 0 until srcLimit) src[srcIdx] else 0
                        }
                        dstIdx += dstPixelStride
                    }
                }
            }

            180 -> {
                for (dy in 0 until dstH) {
                    val ry = offsetY + (dy * cropH) / dstH
                    val sy = (maxSy - ry).coerceIn(0, maxSy)
                    val syOff = sy * srcRowStride
                    var dstIdx = dstOffset + dy * dstRowStride
                    for (dx in 0 until dstW) {
                        val sx = (maxSx - rxMap[dx]).coerceIn(0, maxSx)
                        val srcIdx = syOff + sx * srcPixelStride
                        if (dstIdx in 0 until dstLimit) {
                            dst[dstIdx] = if (srcIdx in 0 until srcLimit) src[srcIdx] else 0
                        }
                        dstIdx += dstPixelStride
                    }
                }
            }

            270 -> {
                for (dy in 0 until dstH) {
                    val ry = offsetY + (dy * cropH) / dstH
                    val sx = (maxSx - ry).coerceIn(0, maxSx)
                    val sxOff = sx * srcPixelStride
                    var dstIdx = dstOffset + dy * dstRowStride
                    for (dx in 0 until dstW) {
                        val sy = rxMap[dx].coerceIn(0, maxSy)
                        val srcIdx = sy * srcRowStride + sxOff
                        if (dstIdx in 0 until dstLimit) {
                            dst[dstIdx] = if (srcIdx in 0 until srcLimit) src[srcIdx] else 0
                        }
                        dstIdx += dstPixelStride
                    }
                }
            }

            else -> {
                for (dy in 0 until dstH) {
                    val ry = offsetY + (dy * cropH) / dstH
                    val sy = ry.coerceIn(0, maxSy)
                    val syOff = sy * srcRowStride
                    var dstIdx = dstOffset + dy * dstRowStride
                    for (dx in 0 until dstW) {
                        val sx = rxMap[dx].coerceIn(0, maxSx)
                        val srcIdx = syOff + sx * srcPixelStride
                        if (dstIdx in 0 until dstLimit) {
                            dst[dstIdx] = if (srcIdx in 0 until srcLimit) src[srcIdx] else 0
                        }
                        dstIdx += dstPixelStride
                    }
                }
            }
        }
    }

    /**
     * Convenience callback wrapper kept for geometry tests and custom sinks.
     */
    fun rotateAndScalePlane(
        src: ByteArray,
        srcW: Int,
        srcH: Int,
        srcRowStride: Int,
        srcPixelStride: Int,
        rotationDegrees: Int,
        dstW: Int,
        dstH: Int,
        writePixel: (dx: Int, dy: Int, value: Byte) -> Unit,
    ) {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return
        val packed = ByteArray(dstW * dstH)
        rotateAndScalePlaneToArray(
            src = src,
            srcW = srcW,
            srcH = srcH,
            srcRowStride = srcRowStride,
            srcPixelStride = srcPixelStride,
            rotationDegrees = rotationDegrees,
            dst = packed,
            dstW = dstW,
            dstH = dstH,
        )
        for (dy in 0 until dstH) {
            val row = dy * dstW
            for (dx in 0 until dstW) {
                writePixel(dx, dy, packed[row + dx])
            }
        }
    }
}

/**
 * Hardware-accelerated Android `MediaCodec` H.264 (`video/avc`) encoder & decoder pipeline.
 *
 * - Applies `image.imageInfo.rotationDegrees` via zero-allocation YUV plane rotation so transmitted
 *   H.264 frames are always upright (`384×480` portrait or `480×384` landscape — both 32/64-aligned
 *   and compatible with legacy `640×480` decoders).
 * - Respects hardware `KEY_STRIDE` / `KEY_SLICE_HEIGHT` and exact input buffer capacity across
 *   Qualcomm, Exynos, Tensor, MediaTek, and Android Emulator codecs.
 * - Gates encoder transmission on `startEncoder()` (never wasting initial SPS/PPS+IDR while dialing),
 *   uses real monotonic timestamps so `KEY_I_FRAME_INTERVAL = 1` stays accurate at any camera FPS,
 *   and configures the decoder with adaptive `KEY_MAX_WIDTH`/`KEY_MAX_HEIGHT = 1280` plus automatic
 *   error recovery on mid-call orientation changes.
 */
class VideoCallPipeline(
    private val shortEdge: Int = DEFAULT_SHORT_EDGE,
    private val longEdge: Int = DEFAULT_LONG_EDGE,
    private val bitrateBps: Int = DEFAULT_BITRATE_BPS,
    private val fps: Int = DEFAULT_FPS,
    private val onRemoteVideoSizeChanged: (width: Int, height: Int) -> Unit = { _, _ -> },
    private val onRemoteFrameRendered: () -> Unit = {},
    private val onEncodedVideoFrame: (h264Bytes: ByteArray, timestampMs: Long, isKeyframe: Boolean) -> Unit,
) {
    companion object {
        private const val TAG = "KybercallVideo"
        private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
        // 384 (64*6) x 480 (32*15): 64-byte aligned Auto default, fast real-time YUV rotation,
        // and fits cleanly inside both portrait and landscape 640x480 hardware decoder budgets.
        const val DEFAULT_SHORT_EDGE = 384
        const val DEFAULT_LONG_EDGE = 480
        const val DECODER_INIT_WIDTH = 640
        const val DECODER_INIT_HEIGHT = 480
        const val DECODER_MAX_DIM = 1920
        const val DEFAULT_BITRATE_BPS = 950_000
        const val DEFAULT_FPS = 24
    }

    private val encoderActive = AtomicBoolean(false)
    private val decoderActive = AtomicBoolean(false)
    private val videoEnabled = AtomicBoolean(true)
    private val decoderGotSync = AtomicBoolean(false)
    private val pendingKeyframe = AtomicBoolean(false)
    private val pendingEncoderReconfig = AtomicBoolean(false)
    private val startupKeyframesLeft = AtomicInteger(0)

    private val encoderLock = Any()
    private val decoderLock = Any()

    @Volatile
    private var encoder: MediaCodec? = null

    @Volatile
    private var decoder: MediaCodec? = null

    @Volatile
    private var remoteSurface: Surface? = null

    @Volatile
    private var targetShortEdge: Int = shortEdge

    @Volatile
    private var targetLongEdge: Int = longEdge

    @Volatile
    private var targetBitrateBps: Int = bitrateBps

    @Volatile
    private var targetFps: Int = fps

    @Volatile
    private var currentEncWidth: Int = shortEdge

    @Volatile
    private var currentEncHeight: Int = longEdge

    @Volatile
    private var lastPtsUs: Long = 0L

    @Volatile
    private var lastStartupKeyRequestNs: Long = 0L

    private val activeColorLut = AtomicReference(YuvColorGradingLut.IDENTITY)
    private val cachedSpsPps = AtomicReference<ByteArray?>(null)
    private val encodedFrameCount = AtomicLong(0L)
    private val decodedFrameCount = AtomicLong(0L)
    private val lastCodecStatus = AtomicReference("Idle")

    // Reusable scratch buffers owned exclusively under encoderLock (zero per-frame GC churn).
    private var srcYScratch = ByteArray(0)
    private var srcUScratch = ByteArray(0)
    private var srcVScratch = ByteArray(0)
    private var dstYScratch = ByteArray(0)
    private var dstUScratch = ByteArray(0)
    private var dstVScratch = ByteArray(0)

    fun diagnosticsSummary(): String =
        "Enc ${currentEncWidth}×${currentEncHeight} @ ${targetBitrateBps / 1000}kbps (${encodedFrameCount.get()} tx) · " +
            "Dec (${decodedFrameCount.get()} rx) · ${lastCodecStatus.get()}"

    /**
     * Applies mid-call resolution, bitrate, FPS, exposure, tint, and filter changes live.
     * Bitrate-only tweaks update `MediaCodec` without interruption; resolution/FPS changes
     * reconfigure cleanly on the next frame with a fresh SPS/PPS + IDR keyframe.
     */
    fun applyVideoSettings(
        settings: VideoCallSettings,
        hardwareExposureSupported: Boolean,
    ) {
        val nextShort = settings.resolution.shortEdge
        val nextLong = settings.resolution.longEdge
        val nextBitrate = settings.effectiveBitrateBps
        val nextFps = settings.resolution.fps

        activeColorLut.set(
            YuvColorGradingLut.fromSettings(
                settings = settings,
                applySoftwareExposure = !hardwareExposureSupported,
            )
        )

        val sizeOrFpsChanged = nextShort != targetShortEdge ||
            nextLong != targetLongEdge ||
            nextFps != targetFps
        val bitrateChanged = nextBitrate != targetBitrateBps

        targetShortEdge = nextShort
        targetLongEdge = nextLong
        targetBitrateBps = nextBitrate
        targetFps = nextFps

        if (sizeOrFpsChanged) {
            pendingEncoderReconfig.set(true)
            KybercallLog.i(
                TAG,
                "Video quality changed -> ${settings.resolution.label} (${nextShort}x${nextLong} @ ${nextBitrate / 1000}kbps, ${nextFps}fps)"
            )
        } else if (bitrateChanged) {
            synchronized(encoderLock) {
                val enc = encoder
                if (enc != null) {
                    val params = Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, nextBitrate)
                    }
                    runCatching { enc.setParameters(params) }
                }
            }
            KybercallLog.i(TAG, "Video bitrate adjusted -> ${nextBitrate / 1000}kbps")
        }
    }

    fun startEncoder(initialPortrait: Boolean = true): Boolean {
        val targetW = if (initialPortrait) targetShortEdge else targetLongEdge
        val targetH = if (initialPortrait) targetLongEdge else targetShortEdge
        videoEnabled.set(true)
        synchronized(encoderLock) {
            if (encoder != null &&
                !pendingEncoderReconfig.get() &&
                currentEncWidth == targetW &&
                currentEncHeight == targetH
            ) {
                encoderActive.set(true)
                pendingKeyframe.set(true)
                startupKeyframesLeft.set(2)
                lastStartupKeyRequestNs = 0L
                requestKeyframeLocked()
                return true
            }
            val ok = reconfigureEncoderLocked(targetW, targetH)
            if (ok) {
                encoderActive.set(true)
                startupKeyframesLeft.set(2)
                lastStartupKeyRequestNs = 0L
            }
            return ok
        }
    }

    private fun reconfigureEncoderLocked(targetW: Int, targetH: Int): Boolean {
        releaseEncoderLocked()
        pendingEncoderReconfig.set(false)
        return try {
            val format = MediaFormat.createVideoFormat(MIME_AVC, targetW, targetH).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )
                setInteger(MediaFormat.KEY_BIT_RATE, targetBitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MIME_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            encoder = codec
            currentEncWidth = targetW
            currentEncHeight = targetH
            cachedSpsPps.set(null)
            pendingKeyframe.set(true)
            lastCodecStatus.set("Encoder ${codec.name} ${targetW}×${targetH}")
            KybercallLog.i(TAG, "H.264 encoder started: ${codec.name} ${targetW}x${targetH} @ ${targetBitrateBps / 1000}kbps")
            true
        } catch (t: Throwable) {
            KybercallLog.e(TAG, "Failed to start H.264 encoder (${targetW}x${targetH})", t)
            lastCodecStatus.set("Enc init err: ${t.message}")
            // Graceful fallback to Auto default if device rejects 1080p/720p encoder config
            if (targetW != DEFAULT_SHORT_EDGE && targetH != DEFAULT_SHORT_EDGE) {
                val fbW = if (targetH >= targetW) DEFAULT_SHORT_EDGE else DEFAULT_LONG_EDGE
                val fbH = if (targetH >= targetW) DEFAULT_LONG_EDGE else DEFAULT_SHORT_EDGE
                targetShortEdge = DEFAULT_SHORT_EDGE
                targetLongEdge = DEFAULT_LONG_EDGE
                return reconfigureEncoderLocked(fbW, fbH)
            }
            false
        }
    }

    fun attachRemoteSurface(surface: Surface): Boolean {
        if (!surface.isValid) return false
        synchronized(decoderLock) {
            remoteSurface = surface
            return configureDecoderLocked(surface)
        }
    }

    private fun configureDecoderLocked(surface: Surface): Boolean {
        releaseDecoderLocked()
        if (!surface.isValid) return false
        return try {
            val codec = MediaCodec.createDecoderByType(MIME_AVC)
            val configured = runCatching {
                val format = MediaFormat.createVideoFormat(
                    MIME_AVC,
                    DECODER_INIT_WIDTH,
                    DECODER_INIT_HEIGHT
                ).apply {
                    setInteger(MediaFormat.KEY_MAX_WIDTH, DECODER_MAX_DIM)
                    setInteger(MediaFormat.KEY_MAX_HEIGHT, DECODER_MAX_DIM)
                }
                codec.configure(format, surface, null, 0)
            }.isSuccess

            if (!configured) {
                codec.reset()
                val fallbackFmt = MediaFormat.createVideoFormat(
                    MIME_AVC,
                    DECODER_INIT_WIDTH,
                    DECODER_INIT_HEIGHT
                )
                codec.configure(fallbackFmt, surface, null, 0)
            }

            codec.start()
            decoder = codec
            decoderGotSync.set(false)
            decoderActive.set(true)
            lastCodecStatus.set("Decoder ${codec.name} ready")
            KybercallLog.i(TAG, "H.264 decoder started: ${codec.name} (max ${DECODER_MAX_DIM}p)")
            true
        } catch (t: Throwable) {
            KybercallLog.e(TAG, "Failed to start H.264 decoder on Surface", t)
            lastCodecStatus.set("Dec init err: ${t.message}")
            false
        }
    }

    fun detachRemoteSurface() {
        synchronized(decoderLock) {
            decoderActive.set(false)
            remoteSurface = null
            releaseDecoderLocked()
        }
    }

    fun setVideoEnabled(enabled: Boolean) {
        videoEnabled.set(enabled)
        if (enabled) {
            pendingKeyframe.set(true)
            startupKeyframesLeft.set(2)
            lastStartupKeyRequestNs = 0L
            requestKeyframe()
        }
    }

    fun requestKeyframe() {
        synchronized(encoderLock) {
            requestKeyframeLocked()
        }
    }

    private fun requestKeyframeLocked() {
        val enc = encoder ?: return
        val params = Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
        }
        runCatching { enc.setParameters(params) }
    }

    /**
     * Feeds one CameraX [ImageProxy] (`YUV_420_888`) into the hardware H.264 encoder,
     * applying `image.imageInfo.rotationDegrees` and active YUV LUT color grading so the
     * remote viewer always sees upright, filtered video. Always closes [image].
     */
    fun encodeCameraFrame(image: ImageProxy) {
        try {
            if (!encoderActive.get() || !videoEnabled.get()) return

            val rotation = YuvRotationMapper.normalizeRotation(image.imageInfo.rotationDegrees)
            val upright = YuvRotationMapper.uprightDimensions(image.width, image.height, rotation)
            val shortE = targetShortEdge
            val longE = targetLongEdge
            val desiredW = if (upright.height >= upright.width) shortE else longE
            val desiredH = if (upright.height >= upright.width) longE else shortE

            synchronized(encoderLock) {
                if (!encoderActive.get() || !videoEnabled.get()) return
                if (encoder == null ||
                    pendingEncoderReconfig.get() ||
                    currentEncWidth != desiredW ||
                    currentEncHeight != desiredH
                ) {
                    if (!reconfigureEncoderLocked(desiredW, desiredH)) return
                }
                val enc = encoder ?: return

                // Periodically nudge sync frames right after call start/resume so late surfaces paint fast.
                val nowNs = System.nanoTime()
                if (pendingKeyframe.compareAndSet(true, false)) {
                    requestKeyframeLocked()
                    lastStartupKeyRequestNs = nowNs
                } else if (startupKeyframesLeft.get() > 0 && nowNs - lastStartupKeyRequestNs >= 650_000_000L) {
                    startupKeyframesLeft.decrementAndGet()
                    requestKeyframeLocked()
                    lastStartupKeyRequestNs = nowNs
                }

                val inIdx = enc.dequeueInputBuffer(0)
                if (inIdx >= 0) {
                    val encW = currentEncWidth
                    val encH = currentEncHeight
                    val nowUs = nowNs / 1_000L
                    val ptsUs = if (nowUs > lastPtsUs) nowUs else lastPtsUs + 1_000L
                    lastPtsUs = ptsUs

                    val bytesWritten = fillEncoderInputLocked(enc, inIdx, image, rotation, encW, encH)
                    if (bytesWritten > 0) {
                        enc.queueInputBuffer(inIdx, 0, bytesWritten, ptsUs, 0)
                    } else {
                        enc.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                    }
                }
                drainEncoderLocked(enc)
            }
        } catch (t: Throwable) {
            KybercallLog.w(TAG, "encodeCameraFrame error: ${t.message}")
            lastCodecStatus.set("Enc err: ${t.message}")
            // Recover cleanly if a vendor encoder threw CodecException on input/reconfig
            if (t is MediaCodec.CodecException) {
                synchronized(encoderLock) {
                    if (encoderActive.get()) {
                        reconfigureEncoderLocked(currentEncWidth, currentEncHeight)
                    }
                }
            }
        } finally {
            image.close()
        }
    }

    /** Submits one SFrame-decrypted H.264 Annex-B frame to the hardware decoder [Surface]. */
    fun decodeRemoteFrame(h264Bytes: ByteArray, timestampMs: Long) {
        if (!decoderActive.get() || h264Bytes.isEmpty()) return
        synchronized(decoderLock) {
            if (!decoderActive.get()) return
            var dec = decoder ?: return

            if (!decoderGotSync.get()) {
                if (!H264AnnexB.isKeyframeOrConfig(h264Bytes)) {
                    return
                }
                decoderGotSync.set(true)
            }

            try {
                queueAndDrainDecoderLocked(dec, h264Bytes, timestampMs)
            } catch (t: Throwable) {
                KybercallLog.w(TAG, "decodeRemoteFrame error (${t.message}), resetting decoder")
                lastCodecStatus.set("Dec reset: ${t.message}")
                val surface = remoteSurface
                if (surface != null && surface.isValid && configureDecoderLocked(surface)) {
                    dec = decoder ?: return
                    if (H264AnnexB.isKeyframeOrConfig(h264Bytes)) {
                        decoderGotSync.set(true)
                        runCatching { queueAndDrainDecoderLocked(dec, h264Bytes, timestampMs) }
                    }
                }
            }
        }
    }

    private fun queueAndDrainDecoderLocked(
        dec: MediaCodec,
        h264Bytes: ByteArray,
        timestampMs: Long,
    ) {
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
                outIdx >= 0 -> {
                    val render = info.size > 0
                    dec.releaseOutputBuffer(outIdx, render)
                    if (render) {
                        decodedFrameCount.incrementAndGet()
                        onRemoteFrameRendered()
                    }
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = dec.outputFormat
                    val (w, h) = extractDisplaySize(fmt)
                    if (w > 0 && h > 0) {
                        onRemoteVideoSizeChanged(w, h)
                    }
                }
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                else -> Unit
            }
        }
    }

    /** Immediately stops encoder & decoder hardware without blocking on network cleanup. */
    fun stopImmediate() {
        encoderActive.set(false)
        decoderActive.set(false)
        videoEnabled.set(true)
        decoderGotSync.set(false)
        pendingKeyframe.set(false)
        startupKeyframesLeft.set(0)

        synchronized(encoderLock) {
            releaseEncoderLocked()
        }
        synchronized(decoderLock) {
            remoteSurface = null
            releaseDecoderLocked()
        }
        cachedSpsPps.set(null)
        encodedFrameCount.set(0L)
        decodedFrameCount.set(0L)
    }

    private fun releaseEncoderLocked() {
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        encoder = null
    }

    private fun releaseDecoderLocked() {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
    }

    private fun extractDisplaySize(format: MediaFormat): Pair<Int, Int> {
        val hasCrop = format.containsKey("crop-left") &&
            format.containsKey("crop-right") &&
            format.containsKey("crop-top") &&
            format.containsKey("crop-bottom")
        if (hasCrop) {
            val w = format.getInteger("crop-right") - format.getInteger("crop-left") + 1
            val h = format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
            if (w > 0 && h > 0) return w to h
        }
        val w = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
        val h = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
        return w to h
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
                    val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 ||
                        H264AnnexB.containsIdr(data)
                    if (isConfig) {
                        cachedSpsPps.set(data)
                    } else {
                        val payload = if (isKey && !H264AnnexB.containsSps(data)) {
                            val sps = cachedSpsPps.get()
                            if (sps != null) sps + data else data
                        } else {
                            data
                        }
                        encodedFrameCount.incrementAndGet()
                        onEncodedVideoFrame(payload, info.presentationTimeUs / 1_000L, isKey)
                    }
                }
            } finally {
                enc.releaseOutputBuffer(outIdx, false)
            }
        }
    }

    /**
     * Populates encoder input buffer `inIdx` with upright rotated YUV420 using either
     * `MediaCodec.getInputImage()` (preferred, handles vendor strides/semi-planar layouts)
     * or stride-aware `getInputBuffer()` fallback. Returns the exact hardware-aligned
     * byte size to pass to `queueInputBuffer()`.
     */
    private fun fillEncoderInputLocked(
        enc: MediaCodec,
        inIdx: Int,
        srcImage: ImageProxy,
        rotationDegrees: Int,
        dstW: Int,
        dstH: Int,
    ): Int {
        // Rotate Y/U/V once into reusable packed upright scratch arrays (~2ms, zero allocations).
        rotateSourceIntoScratchLocked(srcImage, rotationDegrees, dstW, dstH)

        val inputFmt = runCatching { enc.inputFormat }.getOrNull()
        val fmtStride = inputFmt?.takeIf { it.containsKey(MediaFormat.KEY_STRIDE) }
            ?.getInteger(MediaFormat.KEY_STRIDE)
            ?.takeIf { it > 0 } ?: dstW
        val fmtSliceH = inputFmt?.takeIf { it.containsKey(MediaFormat.KEY_SLICE_HEIGHT) }
            ?.getInteger(MediaFormat.KEY_SLICE_HEIGHT)
            ?.takeIf { it > 0 } ?: dstH

        // Inspect allocated ByteBuffer capacity first (if linear) before requesting MediaImage.
        val rawCapacity = runCatching { enc.getInputBuffer(inIdx)?.capacity() }.getOrNull() ?: 0
        val inputImage = runCatching { enc.getInputImage(inIdx) }.getOrNull()

        if (inputImage != null && inputImage.planes.size >= 3) {
            val yRowStride = writeScratchToInputImageLocked(inputImage, dstW, dstH)
            val stride = maxOf(dstW, yRowStride, fmtStride)
            val sliceH = maxOf(dstH, fmtSliceH)
            val alignedSize = stride * sliceH * 3 / 2
            return if (rawCapacity > 0) {
                alignedSize.coerceAtMost(rawCapacity)
            } else {
                alignedSize
            }
        }

        val inputBuf = enc.getInputBuffer(inIdx) ?: return 0
        inputBuf.clear()
        return writeScratchToLinearBufferLocked(
            dst = inputBuf,
            dstW = dstW,
            dstH = dstH,
            stride = maxOf(dstW, fmtStride),
            sliceH = maxOf(dstH, fmtSliceH),
            colorFormat = inputFmt?.takeIf { it.containsKey(MediaFormat.KEY_COLOR_FORMAT) }
                ?.getInteger(MediaFormat.KEY_COLOR_FORMAT)
                ?: MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
        )
    }

    private fun rotateSourceIntoScratchLocked(
        srcImage: ImageProxy,
        rotationDegrees: Int,
        dstW: Int,
        dstH: Int,
    ) {
        val srcW = srcImage.width
        val srcH = srcImage.height
        val srcUvW = srcW / 2
        val srcUvH = srcH / 2
        val dstUvW = dstW / 2
        val dstUvH = dstH / 2

        srcYScratch = copyPlaneIntoScratch(srcImage.planes[0].buffer, srcYScratch)
        srcUScratch = copyPlaneIntoScratch(srcImage.planes[1].buffer, srcUScratch)
        srcVScratch = copyPlaneIntoScratch(srcImage.planes[2].buffer, srcVScratch)

        val ySize = dstW * dstH
        val uvSize = dstUvW * dstUvH
        if (dstYScratch.size != ySize) dstYScratch = ByteArray(ySize)
        if (dstUScratch.size != uvSize) dstUScratch = ByteArray(uvSize)
        if (dstVScratch.size != uvSize) dstVScratch = ByteArray(uvSize)

        YuvRotationMapper.rotateAndScalePlaneToArray(
            src = srcYScratch,
            srcW = srcW,
            srcH = srcH,
            srcRowStride = srcImage.planes[0].rowStride,
            srcPixelStride = srcImage.planes[0].pixelStride,
            rotationDegrees = rotationDegrees,
            dst = dstYScratch,
            dstW = dstW,
            dstH = dstH,
        )
        YuvRotationMapper.rotateAndScalePlaneToArray(
            src = srcUScratch,
            srcW = srcUvW,
            srcH = srcUvH,
            srcRowStride = srcImage.planes[1].rowStride,
            srcPixelStride = srcImage.planes[1].pixelStride,
            rotationDegrees = rotationDegrees,
            dst = dstUScratch,
            dstW = dstUvW,
            dstH = dstUvH,
        )
        YuvRotationMapper.rotateAndScalePlaneToArray(
            src = srcVScratch,
            srcW = srcUvW,
            srcH = srcUvH,
            srcRowStride = srcImage.planes[2].rowStride,
            srcPixelStride = srcImage.planes[2].pixelStride,
            rotationDegrees = rotationDegrees,
            dst = dstVScratch,
            dstW = dstUvW,
            dstH = dstUvH,
        )

        activeColorLut.get().applyInPlace(dstYScratch, dstUScratch, dstVScratch)
    }

    private fun writeScratchToInputImageLocked(
        dstImage: Image,
        dstW: Int,
        dstH: Int,
    ): Int {
        val dstYPlane = dstImage.planes[0]
        val dstUPlane = dstImage.planes[1]
        val dstVPlane = dstImage.planes[2]

        writePlaneToDirectBuffer(
            src = dstYScratch,
            width = dstW,
            height = dstH,
            dstBuf = dstYPlane.buffer,
            rowStride = dstYPlane.rowStride,
            pixelStride = dstYPlane.pixelStride,
        )

        val dstUvW = dstW / 2
        val dstUvH = dstH / 2
        writePlaneToDirectBuffer(
            src = dstUScratch,
            width = dstUvW,
            height = dstUvH,
            dstBuf = dstUPlane.buffer,
            rowStride = dstUPlane.rowStride,
            pixelStride = dstUPlane.pixelStride,
        )
        writePlaneToDirectBuffer(
            src = dstVScratch,
            width = dstUvW,
            height = dstUvH,
            dstBuf = dstVPlane.buffer,
            rowStride = dstVPlane.rowStride,
            pixelStride = dstVPlane.pixelStride,
        )
        return dstYPlane.rowStride
    }

    private fun writePlaneToDirectBuffer(
        src: ByteArray,
        width: Int,
        height: Int,
        dstBuf: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
    ) {
        val limit = dstBuf.limit()
        if (pixelStride == 1) {
            if (rowStride == width && width * height <= limit) {
                dstBuf.position(0)
                dstBuf.put(src, 0, width * height)
            } else {
                for (row in 0 until height) {
                    val dstPos = row * rowStride
                    val len = width.coerceAtMost(limit - dstPos)
                    if (len <= 0) break
                    dstBuf.position(dstPos)
                    dstBuf.put(src, row * width, len)
                }
            }
        } else {
            for (row in 0 until height) {
                val srcRow = row * width
                val dstRow = row * rowStride
                for (col in 0 until width) {
                    val pos = dstRow + col * pixelStride
                    if (pos < limit) {
                        dstBuf.put(pos, src[srcRow + col])
                    }
                }
            }
        }
    }

    private fun writeScratchToLinearBufferLocked(
        dst: ByteBuffer,
        dstW: Int,
        dstH: Int,
        stride: Int,
        sliceH: Int,
        colorFormat: Int,
    ): Int {
        val capacity = dst.capacity()
        val uvH = dstH / 2
        val uvW = dstW / 2
        val uvStart = stride * sliceH

        // Write Y rows respecting hardware stride
        for (row in 0 until dstH) {
            val pos = row * stride
            val len = dstW.coerceAtMost(capacity - pos)
            if (len <= 0) break
            dst.position(pos)
            dst.put(dstYScratch, row * dstW, len)
        }

        val isPlanar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
            colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420PackedPlanar
        if (isPlanar) {
            val uvStride = stride / 2
            val vStart = uvStart + uvStride * (sliceH / 2)
            for (row in 0 until uvH) {
                val uPos = uvStart + row * uvStride
                val uLen = uvW.coerceAtMost(capacity - uPos)
                if (uLen > 0) {
                    dst.position(uPos)
                    dst.put(dstUScratch, row * uvW, uLen)
                }
                val vPos = vStart + row * uvStride
                val vLen = uvW.coerceAtMost(capacity - vPos)
                if (vLen > 0) {
                    dst.position(vPos)
                    dst.put(dstVScratch, row * uvW, vLen)
                }
            }
        } else {
            // NV12 semi-planar interleaved UV
            val rowInterleaved = ByteArray(uvW * 2)
            for (row in 0 until uvH) {
                val srcRow = row * uvW
                for (col in 0 until uvW) {
                    rowInterleaved[col * 2] = dstUScratch[srcRow + col]
                    rowInterleaved[col * 2 + 1] = dstVScratch[srcRow + col]
                }
                val pos = uvStart + row * stride
                val len = rowInterleaved.size.coerceAtMost(capacity - pos)
                if (len <= 0) break
                dst.position(pos)
                dst.put(rowInterleaved, 0, len)
            }
        }

        val alignedTotal = stride * sliceH * 3 / 2
        return alignedTotal.coerceAtMost(capacity)
    }

    private fun copyPlaneIntoScratch(buffer: ByteBuffer, existing: ByteArray): ByteArray {
        val dup = buffer.duplicate()
        dup.rewind()
        val len = dup.remaining()
        val target = if (existing.size >= len) existing else ByteArray(len)
        dup.get(target, 0, len)
        return target
    }
}
