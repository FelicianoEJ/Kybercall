package net.felicianoej.kybercall.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import net.felicianoej.kybercall.media.JpegExifStripper
import net.felicianoej.kybercall.media.PhotoSendQuality
import net.felicianoej.kybercall.security.KybercallSelfDestruct
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max

/**
 * Staged outgoing attachment ready for encrypted transmission (inline `<= 4 MB` or
 * streaming chunked E2EE `/kybercall/file/1` up to `100 MB`).
 */
data class StagedAttachment(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val stagedFilePath: String,
    val previewJpegBytes: ByteArray? = null,
    val previewBitmap: ImageBitmap? = null,
    val sourceUri: Uri? = null,
    val isPhoto: Boolean = false,
    val photoQuality: PhotoSendQuality? = null,
    val qualityHintNote: String? = null,
) {
    fun cleanupTempFile() {
        runCatching { KybercallSelfDestruct.secureOverwriteAndDelete(File(stagedFilePath)) }
    }
}

private fun queryDisplayName(context: Context, uri: Uri, fallback: String): String {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
    return ChatAttachmentHelpers.sanitizeFileName(name, fallback)
}

private fun readExifOrientation(context: Context, uri: Uri): Int {
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
}

private fun exifOrientationMatrix(orientation: Int): Matrix {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
            matrix.setRotate(180f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
    }
    return matrix
}

private fun applyOrientationAndScale(
    decoded: Bitmap,
    orientation: Int,
    maxDimPx: Int?,
): Bitmap {
    val matrix = exifOrientationMatrix(orientation)
    val longest = max(decoded.width, decoded.height)
    val needsScale = maxDimPx != null && longest > maxDimPx
    if (needsScale && maxDimPx != null) {
        val ratio = maxDimPx.toFloat() / longest.toFloat()
        matrix.postScale(ratio, ratio)
    }
    if (matrix.isIdentity) return decoded
    return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
}

private fun buildPreviewThumbnail(
    context: Context,
    uri: Uri,
    orientation: Int,
): Pair<ImageBitmap?, ByteArray?> {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null to null

    val maxDim = max(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (maxDim / sample > ChatAttachmentHelpers.MAX_PREVIEW_THUMB_PX * 2) {
        sample *= 2
    }
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null to null

    val thumb = applyOrientationAndScale(decoded, orientation, ChatAttachmentHelpers.MAX_PREVIEW_THUMB_PX)
    val jpegOut = ByteArrayOutputStream()
    thumb.compress(Bitmap.CompressFormat.JPEG, 70, jpegOut)
    val thumbBytes = jpegOut.toByteArray().takeIf { it.isNotEmpty() && it.size <= 30 * 1024 }
    val previewBitmap = thumb.asImageBitmap()
    if (thumb !== decoded) decoded.recycle()
    return previewBitmap to thumbBytes
}

private fun createStagingFile(context: Context, safeFileName: String): File {
    val dir = File(context.cacheDir, "staging").apply { mkdirs() }
    return File(dir, "${UUID.randomUUID().toString().take(12)}_$safeFileName")
}

/**
 * Prepares a photo according to the selected [PhotoSendQuality] (`STANDARD`, `HIGH`, or `ORIGINAL`).
 *
 * - `STANDARD` / `HIGH`: corrects EXIF rotation upright, scales to `1600 px` or `2560 px`,
 *   and re-encodes as JPEG (automatically stripping all EXIF metadata).
 * - `ORIGINAL`: preserves native resolution & pixel bytes with zero recompression; when
 *   [stripExifMetadata] is true on a JPEG (`<= 32 MB`), strips EXIF/IPTC/COM segments losslessly
 *   via [JpegExifStripper] without touching pixel DCT blocks!
 */
internal fun preparePhotoAttachment(
    context: Context,
    uri: Uri,
    quality: PhotoSendQuality = PhotoSendQuality.STANDARD,
    stripExifMetadata: Boolean = true,
    qualityHintNote: String? = null,
): Result<StagedAttachment> = runCatching {
    val resolver = context.contentResolver
    val orientation = readExifOrientation(context, uri)
    val detectedMime = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "image/jpeg"
    val baseName = queryDisplayName(context, uri, "photo.jpg")

    if (quality == PhotoSendQuality.ORIGINAL) {
        val outFile = createStagingFile(context, baseName)
        var total = 0L
        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(outFile).use { fos ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > ChatAttachmentHelpers.MAX_CHUNKED_FILE_BYTES) {
                        fos.close()
                        KybercallSelfDestruct.secureOverwriteAndDelete(outFile)
                        error("File exceeds 100 MB E2EE transfer limit")
                    }
                    fos.write(buf, 0, read)
                }
            }
        } ?: error("Unable to open selected photo")
        if (total <= 0L) {
            KybercallSelfDestruct.secureOverwriteAndDelete(outFile)
            error("Selected photo is empty")
        }

        // Lossless JPEG EXIF/GPS stripping when requested (preserves 100% of original pixel data)
        val isJpeg = detectedMime.equals("image/jpeg", ignoreCase = true) ||
            baseName.endsWith(".jpg", ignoreCase = true) ||
            baseName.endsWith(".jpeg", ignoreCase = true)
        if (stripExifMetadata && isJpeg && total <= 32L * 1024L * 1024L) {
            val raw = outFile.readBytes()
            val stripped = JpegExifStripper.stripLossless(raw)
            if (stripped.size != raw.size) {
                FileOutputStream(outFile).use { it.write(stripped) }
                total = stripped.size.toLong()
            }
        }

        val (previewBitmap, previewJpeg) = buildPreviewThumbnail(context, uri, orientation)
        return@runCatching StagedAttachment(
            fileName = baseName,
            mimeType = detectedMime,
            sizeBytes = total,
            stagedFilePath = outFile.absolutePath,
            previewJpegBytes = previewJpeg,
            previewBitmap = previewBitmap,
            sourceUri = uri,
            isPhoto = true,
            photoQuality = PhotoSendQuality.ORIGINAL,
            qualityHintNote = qualityHintNote,
        )
    }

    // Compressed path (STANDARD 1600px / 85% or HIGH 2560px / 92%) with EXIF rotation correction
    val maxTargetPx = quality.maxDimensionPx ?: ChatAttachmentHelpers.MAX_PHOTO_DIMENSION_PX
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: error("Unable to open photo")
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("Selected file is not a valid image")

    val maxDim = max(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (maxDim / sample > maxTargetPx * 2) {
        sample *= 2
    }
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: error("Failed to decode photo")

    val orientedAndScaled = applyOrientationAndScale(decoded, orientation, maxTargetPx)

    val finalName = if (baseName.endsWith(".jpg", ignoreCase = true) || baseName.endsWith(".jpeg", ignoreCase = true)) {
        baseName
    } else {
        "${baseName.substringBeforeLast('.')}.jpg"
    }
    val outFile = createStagingFile(context, finalName)
    FileOutputStream(outFile).use { fos ->
        orientedAndScaled.compress(Bitmap.CompressFormat.JPEG, quality.jpegQuality, fos)
    }
    val finalSize = outFile.length()
    if (finalSize > ChatAttachmentHelpers.MAX_CHUNKED_FILE_BYTES) {
        if (orientedAndScaled !== decoded) orientedAndScaled.recycle()
        decoded.recycle()
        KybercallSelfDestruct.secureOverwriteAndDelete(outFile)
        error("Encoded image exceeds 100 MB E2EE limit")
    }

    // Build compact thumbnail preview bytes for chunked offers (> 4 MB) if needed
    val thumbBmp = applyOrientationAndScale(
        orientedAndScaled,
        ExifInterface.ORIENTATION_NORMAL,
        ChatAttachmentHelpers.MAX_PREVIEW_THUMB_PX,
    )
    val thumbOut = ByteArrayOutputStream()
    thumbBmp.compress(Bitmap.CompressFormat.JPEG, 70, thumbOut)
    val previewJpeg = thumbOut.toByteArray().takeIf { it.isNotEmpty() && it.size <= 30 * 1024 }
    val previewBitmap = thumbBmp.asImageBitmap()
    if (thumbBmp !== orientedAndScaled) {
        if (orientedAndScaled !== decoded) orientedAndScaled.recycle()
    }
    if (decoded !== thumbBmp) {
        decoded.recycle()
    }

    StagedAttachment(
        fileName = finalName,
        mimeType = "image/jpeg",
        sizeBytes = finalSize,
        stagedFilePath = outFile.absolutePath,
        previewJpegBytes = previewJpeg,
        previewBitmap = previewBitmap,
        sourceUri = uri,
        isPhoto = true,
        photoQuality = quality,
        qualityHintNote = qualityHintNote,
    )
}

/**
 * Streams any document or raw file (up to 100 MB) into a temporary staging file without loading
 * the whole file into JVM heap.
 */
internal fun prepareDocumentAttachment(context: Context, uri: Uri): Result<StagedAttachment> = runCatching {
    val resolver = context.contentResolver
    val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
    val fileName = queryDisplayName(context, uri, "document.bin")
    val outFile = createStagingFile(context, fileName)

    var total = 0L
    resolver.openInputStream(uri)?.use { input ->
        FileOutputStream(outFile).use { fos ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > ChatAttachmentHelpers.MAX_CHUNKED_FILE_BYTES) {
                    fos.close()
                    KybercallSelfDestruct.secureOverwriteAndDelete(outFile)
                    error("File exceeds 100 MB E2EE transfer limit")
                }
                fos.write(buf, 0, read)
            }
        }
    } ?: error("Unable to open selected file")

    if (total <= 0L) {
        KybercallSelfDestruct.secureOverwriteAndDelete(outFile)
        error("Selected file is empty")
    }

    val isImage = ChatAttachmentHelpers.isImageMime(mimeType)
    val (previewBitmap, previewJpeg) = if (isImage) {
        val orient = readExifOrientation(context, uri)
        buildPreviewThumbnail(context, uri, orient)
    } else {
        null to null
    }

    StagedAttachment(
        fileName = fileName,
        mimeType = mimeType,
        sizeBytes = total,
        stagedFilePath = outFile.absolutePath,
        previewJpegBytes = previewJpeg,
        previewBitmap = previewBitmap,
        sourceUri = if (isImage) uri else null,
        isPhoto = isImage,
        photoQuality = if (isImage) PhotoSendQuality.ORIGINAL else null,
    )
}
