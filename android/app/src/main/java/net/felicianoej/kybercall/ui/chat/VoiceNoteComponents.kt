package net.felicianoej.kybercall.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.felicianoej.kybercall.media.VoiceNotePlayer
import net.felicianoej.kybercall.media.VoicePlaybackState
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import uniffi.kybercall_ffi.FfiChatAttachment

/**
 * Inline encrypted Voice Note player rendered inside both 1:1 and Group chat bubbles.
 */
@Composable
fun VoiceNoteBubbleContent(
    messageId: String,
    durationMs: Int?,
    fileSizeBytes: Long?,
    playbackState: VoicePlaybackState,
    voicePlayer: VoiceNotePlayer,
    onLoadAttachment: suspend (String) -> FfiChatAttachment?,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var loadingAudio by remember(messageId) { mutableStateOf(false) }

    val isThisMessage = playbackState.playingMessageId == messageId
    val isPlaying = isThisMessage && playbackState.isPlaying
    val totalMs = when {
        isThisMessage && playbackState.durationMs > 0 -> playbackState.durationMs
        durationMs != null && durationMs > 0 -> durationMs
        else -> 0
    }
    val currentPosMs = if (isThisMessage) playbackState.positionMs else 0
    val progress = if (totalMs > 0) (currentPosMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f) else 0f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surface.copy(alpha = 0.44f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(cs.primary)
                .clickable(enabled = !loadingAudio) {
                    if (isThisMessage) {
                        voicePlayer.togglePlayPause(messageId, ByteArray(0), totalMs, scope)
                    } else {
                        loadingAudio = true
                        scope.launch {
                            val att = onLoadAttachment(messageId)
                            loadingAudio = false
                            if (att != null && att.data.isNotEmpty()) {
                                val resolvedDur = att.voiceDurationMs?.toInt() ?: totalMs
                                voicePlayer.togglePlayPause(messageId, att.data, resolvedDur, scope)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (loadingAudio) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = cs.onPrimary
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause voice note" else "Play voice note",
                    tint = cs.onPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Voice note",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurface
                )
            }

            Slider(
                value = progress,
                onValueChange = { frac ->
                    if (isThisMessage) {
                        voicePlayer.seekTo(messageId, frac)
                    }
                },
                enabled = isThisMessage,
                colors = SliderDefaults.colors(
                    thumbColor = cs.primary,
                    activeTrackColor = cs.primary,
                    inactiveTrackColor = cs.onSurfaceVariant.copy(alpha = 0.28f),
                    disabledActiveTrackColor = cs.primary.copy(alpha = 0.7f),
                    disabledInactiveTrackColor = cs.onSurfaceVariant.copy(alpha = 0.25f),
                    disabledThumbColor = cs.primary.copy(alpha = 0.7f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val timeLabel = if (isThisMessage) {
                    "${ChatAttachmentHelpers.formatDurationMs(currentPosMs.toLong())} / ${
                        ChatAttachmentHelpers.formatDurationMs(totalMs.toLong())
                    }"
                } else if (totalMs > 0) {
                    ChatAttachmentHelpers.formatDurationMs(totalMs.toLong())
                } else {
                    "Tap to play"
                }
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = cs.onSurfaceVariant
                )
                if (fileSizeBytes != null && fileSizeBytes > 0L) {
                    Text(
                        text = ChatAttachmentHelpers.formatFileSize(fileSizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Live recording dock bar shown in place of the text composer while capturing a voice note.
 */
@Composable
fun VoiceRecordingBar(
    elapsedMs: Long,
    amplitudes: List<Float>,
    onCancel: () -> Unit,
    onStopAndSend: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        IconButton(
            onClick = onCancel,
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(KybercallCrimson.copy(alpha = 0.18f))
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Cancel voice note",
                tint = KybercallCrimson
            )
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(cs.surfaceVariant.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(KybercallCrimson)
            )
            Text(
                text = ChatAttachmentHelpers.formatDurationMs(elapsedMs),
                style = MaterialTheme.typography.labelLarge,
                fontFamily = FontFamily.Monospace,
                color = cs.onSurface
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End)
            ) {
                val bars = if (amplitudes.isEmpty()) List(12) { 0.2f } else amplitudes.takeLast(18)
                bars.forEach { level ->
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height((22f * level.coerceIn(0.15f, 1f)).dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(cs.primary)
                    )
                }
            }
        }

        IconButton(
            onClick = onStopAndSend,
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(cs.primary)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send voice note",
                tint = cs.onPrimary
            )
        }
    }
}
