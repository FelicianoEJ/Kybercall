package org.scytale.app.ui.chat

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.scytale.app.ui.theme.ScytaleAmber
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.scytaleGlass
import org.scytale.app.ui.theme.scytaleGlassTopBarColors
import uniffi.scytale_ffi.FfiChatAttachment
import uniffi.scytale_ffi.FfiChatDeliveryState
import uniffi.scytale_ffi.FfiChatMessage
import uniffi.scytale_ffi.FfiContactInfo
import uniffi.scytale_ffi.FfiTrustState
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

private data class StagedAttachment(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val previewBitmap: ImageBitmap?,
)

private data class LightboxPhoto(
    val messageId: String,
    val fileName: String,
    val sizeBytes: Long,
    val bitmap: ImageBitmap,
)

/**
 * End-to-End Encrypted 1:1 Peer-to-Peer Messaging Screen backed by Signal Protocol
 * PQXDH + Double Ratchet over Iroh QUIC and local SQLCipher persistence.
 *
 * Uses edge-to-edge single-pass `WindowInsets.navigationBars.union(WindowInsets.ime)` padding
 * and `LazyColumn(reverseLayout = true)` so the TopAppBar stays pinned at top and the latest
 * message stays anchored right above the composer without jumping or creating an IME gap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    contact: FfiContactInfo,
    messages: List<FfiChatMessage>,
    onLoadMessages: () -> Unit,
    onMarkRead: () -> Unit,
    onSendMessage: (String) -> Unit,
    onSendAttachment: (caption: String, fileName: String, mimeType: String, bytes: ByteArray) -> Unit,
    onLoadAttachment: suspend (messageId: String) -> FfiChatAttachment?,
    onExportAttachment: suspend (messageId: String) -> Result<Pair<Uri, String>>,
    onRetryMessage: (messageId: String) -> Unit,
    onVoiceCall: () -> Unit,
    onVideoCall: () -> Unit,
    onOpenSafetyNumber: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val cs = MaterialTheme.colorScheme

    var draft by remember { mutableStateOf("") }
    var showAttachTray by remember { mutableStateOf(false) }
    var preparingAttachment by remember { mutableStateOf(false) }
    var stagedAttachment by remember { mutableStateOf<StagedAttachment?>(null) }
    var lightboxPhoto by remember { mutableStateOf<LightboxPhoto?>(null) }

    val reversedMessages = remember(messages) { messages.asReversed() }
    val newestMessageId = messages.lastOrNull()?.messageId
    val newestIsOutgoing = messages.lastOrNull()?.outgoing == true

    LaunchedEffect(contact.peerId) {
        onLoadMessages()
        onMarkRead()
    }

    // Keep the newest message anchored cleanly at bottom (index 0 in reverseLayout)
    // whenever you send a message or a new message arrives while near the bottom.
    LaunchedEffect(newestMessageId) {
        if (messages.isNotEmpty()) {
            if (newestIsOutgoing || listState.firstVisibleItemIndex <= 2) {
                runCatching { listState.animateScrollToItem(0) }
            }
            if (messages.any { !it.outgoing && it.readAtMs == null }) {
                onMarkRead()
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        showAttachTray = false
        if (uri != null) {
            preparingAttachment = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { preparePhotoAttachment(context, uri) }
                preparingAttachment = false
                result
                    .onSuccess { stagedAttachment = it }
                    .onFailure {
                        Toast.makeText(
                            context,
                            it.message ?: "Unable to read selected photo",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
            }
        }
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        showAttachTray = false
        if (uri != null) {
            preparingAttachment = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { prepareDocumentAttachment(context, uri) }
                preparingAttachment = false
                result
                    .onSuccess { stagedAttachment = it }
                    .onFailure {
                        Toast.makeText(
                            context,
                            it.message ?: "Unable to read selected file",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
            }
        }
    }

    fun openExternalAttachment(messageId: String, shareOnly: Boolean = false) {
        scope.launch {
            onExportAttachment(messageId)
                .onSuccess { (uri, mime) ->
                    val intent = if (shareOnly) {
                        Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    } else {
                        Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, mime)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(intent, "Open encrypted attachment"))
                    }.onFailure {
                        val fallback = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(fallback, "Share attachment"))
                        }
                    }
                }
                .onFailure {
                    Toast.makeText(
                        context,
                        it.message ?: "Attachment unavailable",
                        Toast.LENGTH_SHORT
                    ).show()
                }
        }
    }

    val trustColor = when (contact.trustState) {
        FfiTrustState.VERIFIED -> cs.primary
        FfiTrustState.UNVERIFIED -> ScytaleAmber
        FfiTrustState.IDENTITY_CHANGED -> ScytaleCrimson
    }
    val trustText = when (contact.trustState) {
        FfiTrustState.VERIFIED -> "Verified · Signal PQXDH"
        FfiTrustState.UNVERIFIED -> "Unverified · Tap to verify"
        FfiTrustState.IDENTITY_CHANGED -> "Safety Number Changed!"
    }

    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Pinned Glass Top Bar (locked at top regardless of keyboard state)
            TopAppBar(
                colors = scytaleGlassTopBarColors(),
                title = {
                    Column(
                        modifier = Modifier.clickable(onClick = onOpenSafetyNumber)
                    ) {
                        Text(
                            text = contact.alias,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = trustColor,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = trustText,
                                style = MaterialTheme.typography.labelSmall,
                                color = trustColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onVoiceCall) {
                        Icon(Icons.Default.Call, contentDescription = "Voice Call", tint = cs.primary)
                    }
                    IconButton(onClick = onVideoCall) {
                        Icon(Icons.Default.Videocam, contentDescription = "Video Call", tint = cs.secondary)
                    }
                }
            )

            // 2. Bottom-Anchored Message List (reverseLayout = true pins latest message right above composer)
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (reversedMessages.isEmpty()) {
                    item(key = "empty-chat") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Send an encrypted message, photo, or file to ${contact.alias}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .scytaleGlass(shape = RoundedCornerShape(16.dp))
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                } else {
                    items(reversedMessages, key = { it.messageId }) { msg ->
                        ChatMessageBubble(
                            message = msg,
                            timeText = timeFmt.format(Date(msg.sentAtMs)),
                            onLoadAttachment = onLoadAttachment,
                            onOpenPhoto = { bmp ->
                                lightboxPhoto = LightboxPhoto(
                                    messageId = msg.messageId,
                                    fileName = msg.attachmentName ?: "photo.jpg",
                                    sizeBytes = msg.attachmentSize?.toLong() ?: 0L,
                                    bitmap = bmp
                                )
                            },
                            onOpenDocument = { openExternalAttachment(msg.messageId, shareOnly = false) },
                            onRetry = { onRetryMessage(msg.messageId) }
                        )
                    }
                }

                // Placed last in reverseLayout so it sits gracefully at the very top of the thread
                item(key = "e2ee-banner") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .scytaleGlass(shape = RoundedCornerShape(14.dp))
                                .clickable(onClick = onOpenSafetyNumber)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "E2EE via Signal PQXDH + Double Ratchet · Stored in SQLCipher",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 3. Single-Pass Edge-to-Edge Glass Composer Dock (zero double-padding IME gap)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .scytaleGlass(
                        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        elevated = true,
                        borderWidth = 1.dp,
                    )
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            ) {
                // Expandable Attachment Picker Tray (Photos & Documents)
                AnimatedVisibility(
                    visible = showAttachTray,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AttachmentPickerChip(
                                icon = Icons.Default.Image,
                                label = "Photo",
                                tint = cs.primary,
                                onClick = { photoPicker.launch("image/*") },
                                modifier = Modifier.weight(1f)
                            )
                            AttachmentPickerChip(
                                icon = Icons.Default.Description,
                                label = "Document / File",
                                tint = cs.secondary,
                                onClick = { documentPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "Encrypted photos & files up to 8 MB · Use keyboard emoji key for emojis",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant
                        )
                    }
                }

                // Staged attachment preview strip above input row
                val pending = stagedAttachment
                if (pending != null || preparingAttachment) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp)
                            .scytaleGlass(shape = RoundedCornerShape(14.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (preparingAttachment) {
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
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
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
                                Text(
                                    text = "${ChatAttachmentHelpers.formatFileSize(pending.bytes.size.toLong())} · Ready to encrypt",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.primary
                                )
                            }
                            IconButton(
                                onClick = { stagedAttachment = null },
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
                }

                // Composer input row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = { showAttachTray = !showAttachTray },
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(
                                if (showAttachTray) cs.primary.copy(alpha = 0.22f)
                                else cs.surfaceVariant.copy(alpha = 0.55f)
                            )
                    ) {
                        Icon(
                            imageVector = if (showAttachTray) Icons.Default.Close else Icons.Default.AttachFile,
                            contentDescription = "Attach photo or document",
                            tint = if (showAttachTray) cs.primary else cs.onSurface
                        )
                    }

                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = {
                            Text(
                                if (stagedAttachment != null) "Add a caption (optional)…" else "Encrypted message…",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        maxLines = 4,
                        shape = RoundedCornerShape(22.dp),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            autoCorrectEnabled = true,
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = cs.primary.copy(alpha = 0.75f),
                            unfocusedBorderColor = cs.outline.copy(alpha = 0.45f),
                            focusedContainerColor = cs.surface.copy(alpha = 0.30f),
                            unfocusedContainerColor = cs.surface.copy(alpha = 0.22f),
                        ),
                        modifier = Modifier.weight(1f)
                    )

                    val canSend = !preparingAttachment && (draft.isNotBlank() || stagedAttachment != null)
                    IconButton(
                        enabled = canSend,
                        onClick = {
                            val caption = draft.trim()
                            val att = stagedAttachment
                            if (att != null) {
                                draft = ""
                                stagedAttachment = null
                                showAttachTray = false
                                onSendAttachment(caption, att.fileName, att.mimeType, att.bytes)
                            } else if (caption.isNotEmpty()) {
                                draft = ""
                                onSendMessage(caption)
                            }
                        },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                if (canSend) cs.primary else cs.surfaceVariant.copy(alpha = 0.65f)
                            )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send encrypted message",
                            tint = if (canSend) cs.onPrimary else cs.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Full-Screen Photo Lightbox Dialog
        val viewing = lightboxPhoto
        if (viewing != null) {
            Dialog(
                onDismissRequest = { lightboxPhoto = null },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.94f))
                        .statusBarsPadding()
                        .padding(16.dp)
                ) {
                    Image(
                        bitmap = viewing.bitmap,
                        contentDescription = viewing.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .align(Alignment.Center)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .scytaleGlass(shape = RoundedCornerShape(18.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = viewing.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = ChatAttachmentHelpers.formatFileSize(viewing.sizeBytes),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.72f)
                            )
                        }
                        IconButton(onClick = { openExternalAttachment(viewing.messageId, shareOnly = true) }) {
                            Icon(Icons.Default.Share, contentDescription = "Share photo", tint = Color.White)
                        }
                        IconButton(onClick = { lightboxPhoto = null }) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentPickerChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .scytaleGlass(shape = RoundedCornerShape(14.dp), accentTint = tint)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
private fun ChatMessageBubble(
    message: FfiChatMessage,
    timeText: String,
    onLoadAttachment: suspend (messageId: String) -> FfiChatAttachment?,
    onOpenPhoto: (ImageBitmap) -> Unit,
    onOpenDocument: () -> Unit,
    onRetry: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isOutgoing = message.outgoing
    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 5.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 5.dp, bottomEnd = 18.dp)
    }

    val hasAttachment = !message.attachmentName.isNullOrBlank()
    val isImage = hasAttachment && ChatAttachmentHelpers.isImageMime(message.attachmentMime)
    var loadedImage by remember(message.messageId) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(message.messageId, isImage) {
        if (isImage && loadedImage == null) {
            val att = onLoadAttachment(message.messageId)
            if (att != null && att.data.isNotEmpty()) {
                loadedImage = withContext(Dispatchers.IO) {
                    runCatching {
                        BitmapFactory.decodeByteArray(att.data, 0, att.data.size)?.asImageBitmap()
                    }.getOrNull()
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 296.dp)
                .scytaleGlass(
                    shape = bubbleShape,
                    elevated = !isOutgoing,
                    accentTint = if (isOutgoing) cs.primary else null,
                )
                .then(
                    if (isOutgoing && message.deliveryState == FfiChatDeliveryState.FAILED) {
                        Modifier.clickable(onClick = onRetry)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (isImage) {
                val bmp = loadedImage
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = message.attachmentName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 230.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .clickable { onOpenPhoto(bmp) }
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(cs.surfaceVariant.copy(alpha = 0.5f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = cs.primary
                        )
                    }
                }
            } else if (hasAttachment) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(cs.surface.copy(alpha = 0.42f))
                        .clickable(onClick = onOpenDocument)
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                            text = message.attachmentName.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = ChatAttachmentHelpers.formatFileSize(
                                message.attachmentSize?.toLong() ?: 0L
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant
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

            if (message.textUtf8.isNotBlank()) {
                Text(
                    text = message.textUtf8,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface
                )
            }

            Row(
                modifier = Modifier.align(Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant
                )
                if (isOutgoing) {
                    when (message.deliveryState) {
                        FfiChatDeliveryState.SENDING -> {
                            Icon(
                                imageVector = Icons.Default.Schedule,
                                contentDescription = "Sending",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        FfiChatDeliveryState.SENT -> {
                            Icon(
                                imageVector = Icons.Default.Done,
                                contentDescription = "Sent",
                                tint = cs.secondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        FfiChatDeliveryState.DELIVERED -> {
                            Icon(
                                imageVector = Icons.Default.DoneAll,
                                contentDescription = "Delivered",
                                tint = cs.primary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        FfiChatDeliveryState.FAILED -> {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "Failed",
                                tint = ScytaleCrimson,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "Tap to retry",
                                style = MaterialTheme.typography.labelSmall,
                                color = ScytaleCrimson
                            )
                        }
                    }
                }
            }
        }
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

private fun preparePhotoAttachment(context: Context, uri: Uri): Result<StagedAttachment> = runCatching {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: error("Unable to open photo")
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("Selected file is not a valid image")

    val maxDim = max(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (maxDim / sample > ChatAttachmentHelpers.MAX_PHOTO_DIMENSION_PX) {
        sample *= 2
    }
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: error("Failed to decode photo")

    val longest = max(decoded.width, decoded.height)
    val scaled = if (longest > ChatAttachmentHelpers.MAX_PHOTO_DIMENSION_PX) {
        val ratio = ChatAttachmentHelpers.MAX_PHOTO_DIMENSION_PX.toFloat() / longest.toFloat()
        Bitmap.createBitmap(
            decoded, 0, 0, decoded.width, decoded.height,
            Matrix().apply { postScale(ratio, ratio) }, true
        )
    } else {
        decoded
    }

    val baos = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 85, baos)
    val jpegBytes = baos.toByteArray()
    if (jpegBytes.size > ChatAttachmentHelpers.MAX_ATTACHMENT_BYTES) {
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        error("Compressed image exceeds 8 MB limit")
    }

    val previewBitmap = scaled.asImageBitmap()
    if (scaled !== decoded) {
        decoded.recycle()
    }

    val baseName = queryDisplayName(context, uri, "photo.jpg")
    val finalName = if (baseName.endsWith(".jpg", ignoreCase = true) || baseName.endsWith(".jpeg", ignoreCase = true)) {
        baseName
    } else {
        "${baseName.substringBeforeLast('.')}.jpg"
    }
    StagedAttachment(
        fileName = finalName,
        mimeType = "image/jpeg",
        bytes = jpegBytes,
        previewBitmap = previewBitmap,
    )
}

private fun prepareDocumentAttachment(context: Context, uri: Uri): Result<StagedAttachment> = runCatching {
    val resolver = context.contentResolver
    val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
    val fileName = queryDisplayName(context, uri, "document.bin")

    val bytes = resolver.openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > ChatAttachmentHelpers.MAX_ATTACHMENT_BYTES) {
                error("File exceeds 8 MB E2EE limit")
            }
            out.write(buf, 0, read)
        }
        out.toByteArray()
    } ?: error("Unable to open selected file")

    if (bytes.isEmpty()) error("Selected file is empty")

    val preview = if (ChatAttachmentHelpers.isImageMime(mimeType)) {
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
    } else {
        null
    }

    StagedAttachment(
        fileName = fileName,
        mimeType = mimeType,
        bytes = bytes,
        previewBitmap = preview,
    )
}
