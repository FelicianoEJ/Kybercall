package net.felicianoej.kybercall.media

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Selectable on-the-fly video resolution & quality presets.
 * All dimensions are 16/32/64-aligned for clean hardware H.264 encoder compatibility.
 */
enum class VideoResolutionPreset(
    val label: String,
    val detail: String,
    val shortEdge: Int,
    val longEdge: Int,
    val defaultBitrateKbps: Int,
    val fps: Int,
    val captureLongEdge: Int,
) {
    AUTO(
        label = "Auto",
        detail = "Balanced (384×480 · 950 kbps)",
        shortEdge = 384,
        longEdge = 480,
        defaultBitrateKbps = 950,
        fps = 24,
        captureLongEdge = 640,
    ),
    SAVER_360P(
        label = "360p",
        detail = "Data Saver (320×480 · 550 kbps)",
        shortEdge = 320,
        longEdge = 480,
        defaultBitrateKbps = 550,
        fps = 20,
        captureLongEdge = 640,
    ),
    SD_480P(
        label = "480p",
        detail = "Standard (480×640 · 1.3 Mbps)",
        shortEdge = 480,
        longEdge = 640,
        defaultBitrateKbps = 1_300,
        fps = 24,
        captureLongEdge = 640,
    ),
    HD_720P(
        label = "720p HD",
        detail = "Crisp HD (704×960 · 2.4 Mbps)",
        shortEdge = 704,
        longEdge = 960,
        defaultBitrateKbps = 2_400,
        fps = 30,
        captureLongEdge = 1_280,
    ),
    FHD_1080P(
        label = "1080p",
        detail = "High Quality (1088×1440 · 4.0 Mbps)",
        shortEdge = 1_088,
        longEdge = 1_440,
        defaultBitrateKbps = 4_000,
        fps = 30,
        captureLongEdge = 1_920,
    ),
}

/** Real-time YUV color/tone filter presets applied at zero allocation cost via 256-entry LUTs. */
enum class VideoFilterPreset(val label: String) {
    NONE("Natural"),
    WARM("Warm"),
    COOL("Cool"),
    VIVID("Vivid"),
    MONO("B&W"),
    LOW_LIGHT("Low Light"),
}

/**
 * Live mid-call video tuning configuration. Defaults to [VideoResolutionPreset.AUTO] with
 * zero filters and neutral exposure/tint.
 */
data class VideoCallSettings(
    val resolution: VideoResolutionPreset = VideoResolutionPreset.AUTO,
    val customBitrateKbps: Int? = null,
    val exposureEv: Float = 0f,
    val filter: VideoFilterPreset = VideoFilterPreset.NONE,
    val tintShift: Float = 0f, // -1.0f (Cool) .. 0f (Neutral) .. +1.0f (Warm)
) {
    val effectiveBitrateKbps: Int
        get() = (customBitrateKbps ?: resolution.defaultBitrateKbps).coerceIn(300, 6_000)

    val effectiveBitrateBps: Int
        get() = effectiveBitrateKbps * 1_000

    val isAutoDefault: Boolean
        get() = resolution == VideoResolutionPreset.AUTO &&
            customBitrateKbps == null &&
            abs(exposureEv) < 0.05f &&
            filter == VideoFilterPreset.NONE &&
            abs(tintShift) < 0.05f

    companion object {
        val AUTO_DEFAULT = VideoCallSettings()
    }
}

/**
 * Precomputed 256-entry Y, U, and V lookup tables for real-time exposure, contrast, tint,
 * and filter color grading inside the outgoing H.264 YUV pipeline (< 0.3 ms/frame, zero allocations).
 */
class YuvColorGradingLut(
    val isIdentity: Boolean,
    val yLut: ByteArray,
    val uLut: ByteArray,
    val vLut: ByteArray,
) {
    fun applyInPlace(y: ByteArray, u: ByteArray, v: ByteArray) {
        if (isIdentity) return
        for (i in y.indices) {
            y[i] = yLut[y[i].toInt() and 0xFF]
        }
        for (i in u.indices) {
            u[i] = uLut[u[i].toInt() and 0xFF]
        }
        for (i in v.indices) {
            v[i] = vLut[v[i].toInt() and 0xFF]
        }
    }

    companion object {
        val IDENTITY = YuvColorGradingLut(
            isIdentity = true,
            yLut = ByteArray(256) { it.toByte() },
            uLut = ByteArray(256) { it.toByte() },
            vLut = ByteArray(256) { it.toByte() },
        )

        /**
         * Builds precomputed Y/U/V lookup tables from [settings].
         * When [applySoftwareExposure] is false (because hardware CameraX `ExposureCompensation`
         * is actively driving the sensor), only filter/tint/low-light grading is applied in software.
         */
        fun fromSettings(
            settings: VideoCallSettings,
            applySoftwareExposure: Boolean,
        ): YuvColorGradingLut {
            val swEv = if (applySoftwareExposure) settings.exposureEv.coerceIn(-2f, 2f) else 0f
            val tint = settings.tintShift.coerceIn(-1f, 1f)
            val filter = settings.filter

            if (filter == VideoFilterPreset.NONE && abs(swEv) < 0.02f && abs(tint) < 0.02f) {
                return IDENTITY
            }

            val yLut = ByteArray(256)
            val uLut = ByteArray(256)
            val vLut = ByteArray(256)

            // Exposure gain multiplier (0.5x at -2 EV .. 2.0x at +2 EV)
            val evGain = 2.0.pow(swEv.toDouble() * 0.45)

            var uBias = (-tint * 22f).roundToInt()
            var vBias = (tint * 22f).roundToInt()
            var chromaScale = 1.0f

            when (filter) {
                VideoFilterPreset.NONE -> Unit
                VideoFilterPreset.WARM -> {
                    uBias -= 10
                    vBias += 14
                }
                VideoFilterPreset.COOL -> {
                    uBias += 14
                    vBias -= 10
                }
                VideoFilterPreset.VIVID -> {
                    chromaScale = 1.28f
                }
                VideoFilterPreset.MONO -> {
                    chromaScale = 0.0f
                    uBias = 0
                    vBias = 0
                }
                VideoFilterPreset.LOW_LIGHT -> {
                    vBias += 5
                }
            }

            for (i in 0 until 256) {
                var yf = i.toDouble()
                if (abs(swEv) >= 0.02f) {
                    yf = (yf * evGain) + (swEv * 10.0)
                }
                when (filter) {
                    VideoFilterPreset.VIVID -> {
                        // Gentle contrast punch centered at midtone 128
                        yf = 128.0 + (yf - 128.0) * 1.12
                    }
                    VideoFilterPreset.LOW_LIGHT -> {
                        // Shadow lift using gamma ~0.72 + modest gain
                        val norm = (yf / 255.0).coerceIn(0.0, 1.0)
                        yf = norm.pow(0.72) * 255.0 + 8.0
                    }
                    VideoFilterPreset.WARM -> {
                        yf += 4.0
                    }
                    else -> Unit
                }
                yLut[i] = yf.roundToInt().coerceIn(16, 240).toByte()

                if (filter == VideoFilterPreset.MONO) {
                    uLut[i] = 128.toByte()
                    vLut[i] = 128.toByte()
                } else {
                    val uVal = (128f + (i - 128) * chromaScale + uBias).roundToInt().coerceIn(16, 240)
                    val vVal = (128f + (i - 128) * chromaScale + vBias).roundToInt().coerceIn(16, 240)
                    uLut[i] = uVal.toByte()
                    vLut[i] = vVal.toByte()
                }
            }

            return YuvColorGradingLut(
                isIdentity = false,
                yLut = yLut,
                uLut = uLut,
                vLut = vLut,
            )
        }
    }
}
