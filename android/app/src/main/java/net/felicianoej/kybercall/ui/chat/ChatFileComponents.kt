package net.felicianoej.kybercall.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.felicianoej.kybercall.media.PhotoSendQuality
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.kybercallGlass
import uniffi.kybercall_ffi.FfiFileTransferProgress

/**
 * Staged attachment bar above the chat input dock with live size readout, inline vs chunked
 * indicator, peer preference hint badge, and 1-tap `Standard` / `HD` / `Original` override chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StagedAttachmentPreviewBar(
    preparing: Boolean,
    pending: StagedAttachment?,
    onSelectPhotoQuality: (PhotoSendQuality) -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp)
            .kybercallGlass(shape = RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (preparing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = cs.primary
                )
                Text(
                    text = "Preparing encrypted attachment…",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            } else if (pending != null) {
                if (pending.previewBitmap != null) {
                    Image(
                        bitmap = pending.previewBitmap,
                        contentDescription = pending.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(cs.secondary.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            tint = cs.secondary
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pending.fileName,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val modeTag = if (pending.sizeBytes > ChatAttachmentHelpers.INLINE_THRESHOLD_BYTES) {
                        "Chunked E2EE · /kybercall/file/1"
                    } else {
                        "Inline E2EE"
                    }
                    Text(
                        text = "${ChatAttachmentHelpers.formatFileSize(pending.sizeBytes)} · $modeTag",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary
                    )
                }
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Remove attachment",
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        if (!preparing && pending != null && pending.isPhoto && pending.sourceUri != null) {
            if (!pending.qualityHintNote.isNullOrBlank()) {
                Text(
                    text = pending.qualityHintNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.secondary,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PhotoSendQuality.entries.forEach { preset ->
                    FilterChip(
                        selected = pending.photoQuality == preset,
                        onClick = { onSelectPhotoQuality(preset) },
                        label = { Text(preset.shortLabel, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }
    }
}

/**
 * Interactive card rendered inside chat bubbles for chunked E2EE File Offers (`/kybercall/file/1`)
 * that have not yet finished downloading: shows encrypted preview thumbnail (if image), size,
 * live chunk progress bar, and Tap-to-Download / Retry (resumable from completed chunk).
 */
@Composable
internal fun ChunkedFileOfferCard(
    fileName: String,
    mimeType: String?,
    totalBytes: Long,
    transferStatus: String,
    previewJpeg: ByteArray?,
    liveProgress: FfiFileTransferProgress?,
    onDownloadClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isImage = ChatAttachmentHelpers.isImageMime(mimeType)
    val previewBmp = remember(previewJpeg) {
        previewJpeg?.takeIf { it.isNotEmpty() }?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }
    val effectiveStatus = liveProgress?.status ?: transferStatus
    val bytesDone = liveProgress?.bytesDone?.toLong() ?: 0L
    val fraction = if (totalBytes > 0L) (bytesDone.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val sizeText = ChatAttachmentHelpers.formatFileSize(totalBytes)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(cs.surface.copy(alpha = 0.48f))
            .clickable(enabled = effectiveStatus != "downloading", onClick = onDownloadClick)
    ) {
        if (isImage && previewBmp != null) {
            Image(
                bitmap = previewBmp,
                contentDescription = fileName,
                contentScale = ContentScale.Crop,
                alpha = 0.42f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(164.dp)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (effectiveStatus == "failed") KybercallAmber.copy(alpha = 0.24f)
                            else cs.primary.copy(alpha = 0.22f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    when (effectiveStatus) {
                        "downloading" -> CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = cs.primary
                        )
                        "failed" -> Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Retry download",
                            tint = KybercallAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        else -> Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = "Download encrypted file",
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when (effectiveStatus) {
                        "downloading" ->
                            "Downloading ${ChatAttachmentHelpers.formatFileSize(bytesDone)} / $sizeText…"
                        "failed" ->
                            liveProgress?.error?.take(64) ?: "Download paused · Tap to resume ($sizeText)"
                        else ->
                            "Tap to download ($sizeText · E2EE Chunked)"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (effectiveStatus == "failed") KybercallAmber else cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (effectiveStatus == "downloading") {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp)),
                    color = cs.primary,
                    trackColor = cs.surfaceVariant.copy(alpha = 0.6f),
                )
            }
        }
    }
}

/**
 * Completed document (or oversized raw image > 24 MB) card with Open/Share and Save-to-Device buttons.
 */
@Composable
internal fun CompletedDocumentCard(
    fileName: String,
    sizeBytes: Long,
    onOpenDocument: () -> Unit,
    onSaveToDevice: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(cs.surface.copy(alpha = 0.42f))
            .clickable(onClick = onOpenDocument)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(cs.secondary.copy(alpha = 0.22f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Description,
                contentDescription = null,
                tint = cs.secondary,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = fileName,
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${ChatAttachmentHelpers.formatFileSize(sizeBytes)} · Encrypted in vault",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant
            )
        }
        IconButton(
            onClick = onSaveToDevice,
            modifier = Modifier.size(30.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Download,
                contentDescription = "Save to device",
                tint = cs.secondary,
                modifier = Modifier.size(18.dp)
            )
        }
        Icon(
            imageVector = Icons.Default.OpenInNew,
            contentDescription = "Open document",
            tint = cs.primary,
            modifier = Modifier.size(18.dp)
        )
    }
}
