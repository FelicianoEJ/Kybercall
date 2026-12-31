package net.felicianoej.kybercall.ui.chat

import java.util.Locale

/**
 * Pure-Kotlin utilities for E2EE chat attachment sizing, MIME inspection, and filename hygiene.
 */
object ChatAttachmentHelpers {
    const val INLINE_THRESHOLD_BYTES: Long = 4L * 1024L * 1024L
    const val MAX_ATTACHMENT_BYTES: Int = 24 * 1024 * 1024
    const val MAX_CHUNKED_FILE_BYTES: Long = 100L * 1024L * 1024L
    const val MAX_PHOTO_DIMENSION_PX: Int = 1600
    const val MAX_PHOTO_HD_DIMENSION_PX: Int = 2560
    const val MAX_PREVIEW_THUMB_PX: Int = 320

    fun isImageMime(mimeType: String?): Boolean =
        mimeType?.trim()?.lowercase(Locale.US)?.startsWith("image/") == true

    fun isAudioMime(mimeType: String?): Boolean =
        mimeType?.trim()?.lowercase(Locale.US)?.startsWith("audio/") == true

    fun formatDurationMs(durationMs: Long): String {
        val totalSecs = ((durationMs.coerceAtLeast(0L) + 500L) / 1000L)
        val mins = totalSecs / 60L
        val secs = totalSecs % 60L
        return String.format(Locale.US, "%d:%02d", mins, secs)
    }

    fun formatFileSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            safe >= 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }

    fun sanitizeFileName(raw: String?, fallback: String = "attachment.bin"): String {
        val cleaned = raw
            ?.trim()
            ?.replace(Regex("[\\\\/:*?\"<>|\\r\\n]+"), "_")
            ?.replace(Regex("\\.{2,}"), "_")
            ?.trim('.', '_', ' ')
            ?.take(96)
        return if (cleaned.isNullOrBlank()) fallback else cleaned
    }
}
