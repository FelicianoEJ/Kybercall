package org.scytale.app.ui.chat

import java.util.Locale

/**
 * Pure-Kotlin utilities for E2EE chat attachment sizing, MIME inspection, and filename hygiene.
 */
object ChatAttachmentHelpers {
    const val MAX_ATTACHMENT_BYTES: Int = 8 * 1024 * 1024
    const val MAX_PHOTO_DIMENSION_PX: Int = 1600

    fun isImageMime(mimeType: String?): Boolean =
        mimeType?.trim()?.lowercase(Locale.US)?.startsWith("image/") == true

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
