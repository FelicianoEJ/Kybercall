package net.felicianoej.kybercall.media

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.felicianoej.kybercall.security.KybercallSelfDestruct
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Outgoing photo encoding policy selected in Storage & Media settings or overridden per photo.
 */
enum class PhotoSendQuality(
    val wireCode: Int,
    val label: String,
    val shortLabel: String,
    val maxDimensionPx: Int?,
    val jpegQuality: Int,
    val subtitle: String,
) {
    STANDARD(
        wireCode = 1,
        label = "Standard (1600 px · 85%)",
        shortLabel = "Standard",
        maxDimensionPx = 1600,
        jpegQuality = 85,
        subtitle = "Fast & compact JPEG · EXIF stripped",
    ),
    HIGH(
        wireCode = 2,
        label = "HD (2560 px · 92%)",
        shortLabel = "HD",
        maxDimensionPx = 2560,
        jpegQuality = 92,
        subtitle = "Crisp high-res JPEG · EXIF stripped",
    ),
    ORIGINAL(
        wireCode = 3,
        label = "Original (Uncompressed)",
        shortLabel = "Original",
        maxDimensionPx = null,
        jpegQuality = 100,
        subtitle = "Full native resolution & format · up to 100 MB",
    );

    companion object {
        fun fromWireCode(code: Int): PhotoSendQuality = when (code) {
            2 -> HIGH
            3 -> ORIGINAL
            else -> STANDARD
        }
    }
}

/**
 * Advisory incoming photo quality preference advertised to contacts (Option 3).
 * Piggybacked on outgoing Signal ChatEnvelopes and broadcast via PeerMediaPreference.
 */
enum class IncomingMediaPreference(
    val wireCode: Int,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
) {
    NO_PREFERENCE(
        wireCode = 0,
        label = "No Preference",
        shortLabel = "Any",
        subtitle = "Peers send using their own default photo quality",
    ),
    PREFER_STANDARD(
        wireCode = 1,
        label = "Prefer Standard (1600 px)",
        shortLabel = "Standard",
        subtitle = "Asks peers to compress photos to save data & storage",
    ),
    PREFER_HIGH(
        wireCode = 2,
        label = "Prefer HD (2560 px)",
        shortLabel = "HD",
        subtitle = "Asks peers to cap photos at HD instead of full RAW/Original",
    ),
    PREFER_ORIGINAL(
        wireCode = 3,
        label = "Prefer Original (Uncompressed)",
        shortLabel = "Original",
        subtitle = "Tells peers you prefer full-resolution uncompressed photos",
    );

    companion object {
        fun fromWireCode(code: Int): IncomingMediaPreference = when (code) {
            1 -> PREFER_STANDARD
            2 -> PREFER_HIGH
            3 -> PREFER_ORIGINAL
            else -> NO_PREFERENCE
        }
    }
}

data class KybercallMediaConfig(
    val photoSendQuality: PhotoSendQuality = PhotoSendQuality.STANDARD,
    val stripExifMetadata: Boolean = true,
    val respectPeerQualityHint: Boolean = true,
    val incomingPreference: IncomingMediaPreference = IncomingMediaPreference.NO_PREFERENCE,
    val autoDownloadWifiMb: Int = 25,
    val autoDownloadCellularMb: Int = 5,
    val autoClearExportCache: Boolean = true,
)

data class ResolvedPhotoQuality(
    val quality: PhotoSendQuality,
    val influencedByPeerHint: Boolean,
    val hintBanner: String?,
)

data class StorageUsageSnapshot(
    val vaultDbBytes: Long,
    val e2eeBlobsBytes: Long,
    val exportCacheBytes: Long,
    val blobCount: Int,
) {
    val totalEncryptedBytes: Long get() = vaultDbBytes + e2eeBlobsBytes
}

/**
 * Pure-Kotlin media quality negotiation & receiver auto-download policy (JVM unit-tested).
 */
object MediaPolicyEvaluator {

    fun resolveEffectivePhotoQuality(
        localDefault: PhotoSendQuality,
        peerWireHint: Int,
        respectPeerHint: Boolean,
    ): ResolvedPhotoQuality {
        val peerPref = IncomingMediaPreference.fromWireCode(peerWireHint)
        if (!respectPeerHint || peerPref == IncomingMediaPreference.NO_PREFERENCE) {
            return ResolvedPhotoQuality(localDefault, influencedByPeerHint = false, hintBanner = null)
        }
        return when (peerPref) {
            IncomingMediaPreference.NO_PREFERENCE ->
                ResolvedPhotoQuality(localDefault, influencedByPeerHint = false, hintBanner = null)

            IncomingMediaPreference.PREFER_STANDARD -> {
                if (localDefault == PhotoSendQuality.STANDARD) {
                    ResolvedPhotoQuality(PhotoSendQuality.STANDARD, false, "Peer prefers Standard")
                } else {
                    ResolvedPhotoQuality(
                        quality = PhotoSendQuality.STANDARD,
                        influencedByPeerHint = true,
                        hintBanner = "Auto-adjusted to Standard (peer preference) · Tap chip to override",
                    )
                }
            }

            IncomingMediaPreference.PREFER_HIGH -> {
                if (localDefault == PhotoSendQuality.ORIGINAL) {
                    ResolvedPhotoQuality(
                        quality = PhotoSendQuality.HIGH,
                        influencedByPeerHint = true,
                        hintBanner = "Auto-adjusted to HD (peer preference) · Tap chip to override",
                    )
                } else {
                    ResolvedPhotoQuality(localDefault, false, "Peer prefers HD")
                }
            }

            IncomingMediaPreference.PREFER_ORIGINAL -> {
                if (localDefault != PhotoSendQuality.ORIGINAL) {
                    ResolvedPhotoQuality(
                        quality = PhotoSendQuality.ORIGINAL,
                        influencedByPeerHint = true,
                        hintBanner = "Auto-set to Original (peer preference) · Tap chip to override",
                    )
                } else {
                    ResolvedPhotoQuality(PhotoSendQuality.ORIGINAL, false, "Peer prefers Original")
                }
            }
        }
    }

    fun shouldAutoDownload(
        fileSizeBytes: Long,
        isUnmeteredWifi: Boolean,
        config: KybercallMediaConfig,
    ): Boolean {
        if (fileSizeBytes <= 0L) return false
        val limitMb = if (isUnmeteredWifi) config.autoDownloadWifiMb else config.autoDownloadCellularMb
        if (limitMb <= 0) return false
        return fileSizeBytes <= limitMb.toLong() * 1024L * 1024L
    }

    fun formatAutoDownloadLabel(limitMb: Int): String =
        if (limitMb <= 0) "Always ask" else "Up to $limitMb MB"
}

/**
 * Pure-Kotlin lossless JPEG metadata stripper (JVM unit-tested).
 *
 * Strips EXIF/XMP (`APP1` 0xFFE1), IPTC (`APP13` 0xFFED), and Comment (`COM` 0xFFFE) segments
 * directly from the JPEG container without decoding or re-encoding a single pixel/DCT block,
 * preserving ICC color profiles (`APP2`) and JFIF headers (`APP0`).
 */
object JpegExifStripper {

    fun stripLossless(input: ByteArray): ByteArray {
        if (input.size < 4) return input
        if ((input[0].toInt() and 0xFF) != 0xFF || (input[1].toInt() and 0xFF) != 0xD8) {
            return input // Not a JPEG
        }
        val out = ByteArrayOutputStream(input.size)
        out.write(0xFF)
        out.write(0xD8)

        var pos = 2
        while (pos < input.size) {
            // Skip any fill 0xFF padding bytes before a marker
            if ((input[pos].toInt() and 0xFF) != 0xFF) {
                return input // Malformed structure; fail safe and return unmodified original
            }
            while (pos < input.size && (input[pos].toInt() and 0xFF) == 0xFF) {
                pos++
            }
            if (pos >= input.size) break

            val marker = input[pos].toInt() and 0xFF
            pos++

            // Start of Scan (0xDA) or End of Image (0xD9): copy remainder verbatim
            if (marker == 0xDA || marker == 0xD9) {
                out.write(0xFF)
                out.write(marker)
                if (pos < input.size) {
                    out.write(input, pos, input.size - pos)
                }
                return out.toByteArray()
            }

            // Standalone markers with no payload length (RST0..RST7, TEM)
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(0xFF)
                out.write(marker)
                continue
            }

            if (pos + 2 > input.size) return input
            val segLen = ((input[pos].toInt() and 0xFF) shl 8) or (input[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > input.size) return input

            val shouldStrip = marker == 0xE1 || marker == 0xED || marker == 0xFE
            if (!shouldStrip) {
                out.write(0xFF)
                out.write(marker)
                out.write(input, pos, segLen)
            }
            pos += segLen
        }
        return out.toByteArray()
    }
}

class KybercallMediaStore(context: Context) {

    companion object {
        private const val PREFS_NAME = "kybercall_media_prefs"
        private const val KEY_PHOTO_QUALITY = "photo_send_quality"
        private const val KEY_STRIP_EXIF = "strip_exif_metadata"
        private const val KEY_RESPECT_PEER_HINT = "respect_peer_hint"
        private const val KEY_INCOMING_PREF = "incoming_photo_pref"
        private const val KEY_AUTO_DL_WIFI_MB = "auto_dl_wifi_mb"
        private const val KEY_AUTO_DL_CELL_MB = "auto_dl_cell_mb"
        private const val KEY_AUTO_CLEAR_CACHE = "auto_clear_export_cache"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(loadFromPrefs())
    val config: StateFlow<KybercallMediaConfig> = _config.asStateFlow()

    fun update(transform: (KybercallMediaConfig) -> KybercallMediaConfig): KybercallMediaConfig {
        val next = transform(_config.value)
        saveToPrefs(next)
        _config.value = next
        return next
    }

    fun resetAndClear() {
        prefs.edit().clear().commit()
        _config.value = KybercallMediaConfig()
    }

    fun measureStorageUsage(context: Context): StorageUsageSnapshot {
        val filesDir = context.filesDir
        val vaultFiles = listOf(
            File(filesDir, "kybercall_vault.sqlite"),
            File(filesDir, "kybercall_vault.sqlite-wal"),
            File(filesDir, "kybercall_vault.sqlite-shm"),
        )
        val vaultBytes = vaultFiles.sumOf { if (it.exists()) it.length() else 0L }

        val blobDir = File(filesDir, "e2ee_blobs")
        val blobFiles = blobDir.listFiles()?.filter { it.isFile }.orEmpty()
        val blobBytes = blobFiles.sumOf { it.length() }

        val exportCacheDir = File(context.cacheDir, "attachments")
        val stagingDir = File(context.cacheDir, "staging")
        val cacheBytes = dirSize(exportCacheDir) + dirSize(stagingDir)

        return StorageUsageSnapshot(
            vaultDbBytes = vaultBytes,
            e2eeBlobsBytes = blobBytes,
            exportCacheBytes = cacheBytes,
            blobCount = blobFiles.size,
        )
    }

    fun shredExportCache(context: Context): Int {
        var shredded = 0
        for (dirName in listOf("attachments", "staging")) {
            val dir = File(context.cacheDir, dirName)
            val files = dir.listFiles().orEmpty()
            for (f in files) {
                KybercallSelfDestruct.secureOverwriteAndDelete(f)
                if (!f.exists()) {
                    shredded++
                }
            }
        }
        return shredded
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    private fun loadFromPrefs(): KybercallMediaConfig = KybercallMediaConfig(
        photoSendQuality = PhotoSendQuality.fromWireCode(
            prefs.getInt(KEY_PHOTO_QUALITY, PhotoSendQuality.STANDARD.wireCode)
        ),
        stripExifMetadata = prefs.getBoolean(KEY_STRIP_EXIF, true),
        respectPeerQualityHint = prefs.getBoolean(KEY_RESPECT_PEER_HINT, true),
        incomingPreference = IncomingMediaPreference.fromWireCode(
            prefs.getInt(KEY_INCOMING_PREF, IncomingMediaPreference.NO_PREFERENCE.wireCode)
        ),
        autoDownloadWifiMb = prefs.getInt(KEY_AUTO_DL_WIFI_MB, 25).coerceIn(0, 100),
        autoDownloadCellularMb = prefs.getInt(KEY_AUTO_DL_CELL_MB, 5).coerceIn(0, 100),
        autoClearExportCache = prefs.getBoolean(KEY_AUTO_CLEAR_CACHE, true),
    )

    private fun saveToPrefs(cfg: KybercallMediaConfig) {
        prefs.edit()
            .putInt(KEY_PHOTO_QUALITY, cfg.photoSendQuality.wireCode)
            .putBoolean(KEY_STRIP_EXIF, cfg.stripExifMetadata)
            .putBoolean(KEY_RESPECT_PEER_HINT, cfg.respectPeerQualityHint)
            .putInt(KEY_INCOMING_PREF, cfg.incomingPreference.wireCode)
            .putInt(KEY_AUTO_DL_WIFI_MB, cfg.autoDownloadWifiMb.coerceIn(0, 100))
            .putInt(KEY_AUTO_DL_CELL_MB, cfg.autoDownloadCellularMb.coerceIn(0, 100))
            .putBoolean(KEY_AUTO_CLEAR_CACHE, cfg.autoClearExportCache)
            .apply()
    }
}
