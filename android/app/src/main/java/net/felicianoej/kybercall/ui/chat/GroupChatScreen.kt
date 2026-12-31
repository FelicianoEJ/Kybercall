package net.felicianoej.kybercall.ui.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.felicianoej.kybercall.media.PhotoSendQuality
import net.felicianoej.kybercall.media.KybercallMediaConfig
import net.felicianoej.kybercall.media.VoiceNotePlayer
import net.felicianoej.kybercall.media.VoiceNoteRecorder
import net.felicianoej.kybercall.media.VoicePlaybackState
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.kybercallGlass
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors
import uniffi.kybercall_ffi.FfiChatAttachment
import uniffi.kybercall_ffi.FfiChatDeliveryState
import uniffi.kybercall_ffi.FfiContactInfo
import uniffi.kybercall_ffi.FfiFileTransferProgress
import uniffi.kybercall_ffi.FfiGroupChat
import uniffi.kybercall_ffi.FfiGroupMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Serverless End-to-End Encrypted Group Chat Screen powered by pairwise `libsignal` PQXDH +
 * Double Ratchet fan-out over Iroh QUIC with automatic SQLCipher offline delivery queuing
 * and chunked E2EE file offers over `/kybercall/file/1`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupChatScreen(
    group: FfiGroupChat,
    contacts: List<FfiContactInfo>,
    messages: List<FfiGroupMessage>,
    mediaConfig: KybercallMediaConfig,
    fileTransferProgress: Map<String, FfiFileTransferProgress>,
    voicePlayer: VoiceNotePlayer,
    onLoadMessages: () -> Unit,
    onMarkRead: () -> Unit,
    onSendMessage: (String) -> Unit,
    onSendAttachment: (caption: String, fileName: String, mimeType: String, bytes: ByteArray, voiceDurationMs: Int?) -> Unit,
    onSendFileFromPath: (caption: String, fileName: String, mimeType: String, stagedFilePath: String, previewJpeg: ByteArray?) -> Unit,
    onDownloadFileTransfer: (transferId: String) -> Unit,
    onLoadAttachment: suspend (messageId: String) -> FfiChatAttachment?,
    onExportAttachment: suspend (messageId: String) -> Result<Pair<Uri, String>>,
    onSaveAttachmentToDevice: suspend (messageId: String) -> Result<String>,
    onRetryMessage: (messageId: String) -> Unit,
    onRenameGroup: (String) -> Unit,
    onAddMember: (peerId: String) -> Unit,
    onLeaveGroup: () -> Unit,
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
    var showGroupInfoDialog by remember { mutableStateOf(false) }

    val voiceRecorder = remember { VoiceNoteRecorder(context) }
    val isRecordingVoice by voiceRecorder.isRecording.collectAsState()
    val recordingElapsedMs by voiceRecorder.elapsedMs.collectAsState()
    val recordingAmplitudes by voiceRecorder.amplitudes.collectAsState()
    val playbackState by voicePlayer.state.collectAsState()

    DisposableEffect(Unit) {
        onDispose {
            voiceRecorder.cancel()
            voicePlayer.stop()
            stagedAttachment?.cleanupTempFile()
        }
    }

    fun finishAndSendVoiceNote() {
        scope.launch {
            val res = withContext(Dispatchers.IO) { voiceRecorder.stopAndRead() }
            res.onSuccess { note ->
                onSendAttachment("", note.fileName, note.mimeType, note.bytes, note.durationMs)
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "Voice note discarded", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voicePlayer.stop()
            voiceRecorder.start(scope) { finishAndSendVoiceNote() }
                .onFailure {
                    Toast.makeText(context, it.message ?: "Microphone unavailable", Toast.LENGTH_SHORT).show()
                }
        } else {
            Toast.makeText(context, "Microphone permission required for voice notes", Toast.LENGTH_SHORT).show()
        }
    }

    fun stagePhotoWithQuality(uri: Uri, quality: PhotoSendQuality) {
        preparingAttachment = true
        scope.launch {
            val previous = stagedAttachment
            val result = withContext(Dispatchers.IO) {
                preparePhotoAttachment(
                    context = context,
                    uri = uri,
                    quality = quality,
                    stripExifMetadata = mediaConfig.stripExifMetadata,
                )
            }
            preparingAttachment = false
            result
                .onSuccess { next ->
                    previous?.cleanupTempFile()
                    stagedAttachment = next
                }
                .onFailure {
                    Toast.makeText(context, it.message ?: "Unable to read photo", Toast.LENGTH_SHORT).show()
                }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        showAttachTray = false
        if (uri != null) {
            stagePhotoWithQuality(uri, mediaConfig.photoSendQuality)
        }
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        showAttachTray = false
        if (uri != null) {
            preparingAttachment = true
            scope.launch {
                val previous = stagedAttachment
                val result = withContext(Dispatchers.IO) { prepareDocumentAttachment(context, uri) }
                preparingAttachment = false
                result
                    .onSuccess { next ->
                        previous?.cleanupTempFile()
                        stagedAttachment = next
                    }
                    .onFailure {
                        Toast.makeText(context, it.message ?: "Unable to read file", Toast.LENGTH_SHORT).show()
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
                    }
                }
                .onFailure {
                    Toast.makeText(context, it.message ?: "Attachment unavailable", Toast.LENGTH_SHORT).show()
                }
        }
    }

    val reversedMessages = remember(messages) { messages.asReversed() }
    val newestMessageId = messages.lastOrNull()?.messageId
    val newestIsOutgoing = messages.lastOrNull()?.outgoing == true

    LaunchedEffect(group.groupId) {
        onLoadMessages()
        onMarkRead()
    }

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

    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val totalParticipants = group.memberPeerIds.size + 1

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = {
                    Column(modifier = Modifier.clickable { showGroupInfoDialog = true }) {
                        Text(
                            text = group.name,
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
                                tint = cs.primary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "$totalParticipants members · Signal PQXDH mesh",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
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
                    IconButton(onClick = { showGroupInfoDialog = true }) {
                        Icon(Icons.Default.Group, contentDescription = "Group members & settings", tint = cs.primary)
                    }
                }
            )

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
                    item(key = "empty-group") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Send an encrypted message, photo, file, or voice note to ${group.name}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .kybercallGlass(shape = RoundedCornerShape(16.dp))
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                } else {
                    items(reversedMessages, key = { it.messageId }) { msg ->
                        val liveTransfer = msg.fileTransferId?.let { fileTransferProgress[it] }
                        GroupMessageBubble(
                            message = msg,
                            timeText = timeFmt.format(Date(msg.sentAtMs)),
                            liveTransferProgress = liveTransfer,
                            playbackState = playbackState,
                            voicePlayer = voicePlayer,
                            onLoadAttachment = onLoadAttachment,
                            onDownloadTransfer = { tid -> onDownloadFileTransfer(tid) },
                            onOpenPhoto = { bmp ->
                                lightboxPhoto = LightboxPhoto(
                                    messageId = msg.messageId,
                                    fileName = msg.attachmentName ?: "photo.jpg",
                                    sizeBytes = msg.attachmentSize?.toLong() ?: 0L,
                                    bitmap = bmp
                                )
                            },
                            onOpenDocument = { openExternalAttachment(msg.messageId, shareOnly = false) },
                            onSaveToDevice = {
                                scope.launch {
                                    onSaveAttachmentToDevice(msg.messageId)
                                        .onSuccess { dest ->
                                            Toast.makeText(context, "Saved to $dest", Toast.LENGTH_SHORT).show()
                                        }
                                        .onFailure { err ->
                                            Toast.makeText(context, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
                                        }
                                }
                            },
                            onRetry = { onRetryMessage(msg.messageId) }
                        )
                    }
                }

                item(key = "group-e2ee-banner") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .kybercallGlass(shape = RoundedCornerShape(14.dp))
                                .clickable { showGroupInfoDialog = true }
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
                                text = "Serverless group · Pairwise Signal PQXDH fan-out · Auto-queued offline",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Glass Composer Dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .kybercallGlass(
                        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        elevated = true,
                        borderWidth = 1.dp,
                    )
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            ) {
                if (isRecordingVoice) {
                    VoiceRecordingBar(
                        elapsedMs = recordingElapsedMs,
                        amplitudes = recordingAmplitudes,
                        onCancel = { voiceRecorder.cancel() },
                        onStopAndSend = { finishAndSendVoiceNote() }
                    )
                } else {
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
                                    label = "Photo (${mediaConfig.photoSendQuality.shortLabel})",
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
                                text = "Files ≤ 4 MB sent inline · Large files up to 100 MB chunk-encrypted over /kybercall/file/1",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }

                    val pending = stagedAttachment
                    if (pending != null || preparingAttachment) {
                        StagedAttachmentPreviewBar(
                            preparing = preparingAttachment,
                            pending = pending,
                            onSelectPhotoQuality = { chosen ->
                                val src = pending?.sourceUri
                                if (src != null && chosen != pending.photoQuality) {
                                    stagePhotoWithQuality(src, chosen)
                                }
                            },
                            onRemove = {
                                stagedAttachment?.cleanupTempFile()
                                stagedAttachment = null
                            }
                        )
                    }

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
                                    if (stagedAttachment != null) "Add a caption (optional)…" else "Message ${group.name}…",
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
                        if (canSend) {
                            IconButton(
                                onClick = {
                                    val caption = draft.trim()
                                    val att = stagedAttachment
                                    if (att != null) {
                                        draft = ""
                                        stagedAttachment = null
                                        showAttachTray = false
                                        onSendFileFromPath(
                                            caption,
                                            att.fileName,
                                            att.mimeType,
                                            att.stagedFilePath,
                                            att.previewJpegBytes,
                                        )
                                    } else if (caption.isNotEmpty()) {
                                        draft = ""
                                        onSendMessage(caption)
                                    }
                                },
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(cs.primary)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send group message",
                                    tint = cs.onPrimary
                                )
                            }
                        } else {
                            IconButton(
                                enabled = !preparingAttachment,
                                onClick = {
                                    showAttachTray = false
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        voicePlayer.stop()
                                        voiceRecorder.start(scope) { finishAndSendVoiceNote() }
                                            .onFailure {
                                                Toast.makeText(
                                                    context,
                                                    it.message ?: "Microphone unavailable",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                    } else {
                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(cs.secondary.copy(alpha = 0.24f))
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Record group voice note",
                                    tint = cs.secondary
                                )
                            }
                        }
                    }
                }
            }
        }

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
                            .kybercallGlass(shape = RoundedCornerShape(18.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(viewing.fileName, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(ChatAttachmentHelpers.formatFileSize(viewing.sizeBytes), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.72f))
                        }
                        IconButton(onClick = {
                            scope.launch {
                                onSaveAttachmentToDevice(viewing.messageId)
                                    .onSuccess { dest ->
                                        Toast.makeText(context, "Saved to $dest", Toast.LENGTH_SHORT).show()
                                    }
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
                                    }
                            }
                        }) {
                            Icon(Icons.Default.Download, contentDescription = "Save to Gallery", tint = Color.White)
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

        if (showGroupInfoDialog) {
            GroupInfoDialog(
                group = group,
                contacts = contacts,
                onRename = { newName ->
                    onRenameGroup(newName)
                },
                onAddMember = { peerId ->
                    onAddMember(peerId)
                },
                onLeaveGroup = {
                    showGroupInfoDialog = false
                    onLeaveGroup()
                },
                onDismiss = { showGroupInfoDialog = false }
            )
        }
    }
}

@Composable
private fun GroupInfoDialog(
    group: FfiGroupChat,
    contacts: List<FfiContactInfo>,
    onRename: (String) -> Unit,
    onAddMember: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var renameText by remember(group.name) { mutableStateOf(group.name) }
    val contactsById = remember(contacts) { contacts.associateBy { it.peerId } }
    val addableContacts = remember(contacts, group.memberPeerIds) {
        contacts.filter { it.peerId !in group.memberPeerIds }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypted Group Info") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Group Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (renameText.trim().isNotEmpty() && renameText.trim() != group.name) {
                    OutlinedButton(
                        onClick = { onRename(renameText.trim()) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save Group Name")
                    }
                }

                Text(
                    text = "Members (${group.memberPeerIds.size + 1})",
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.primary
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "• You (Local Device)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface
                    )
                    group.memberPeerIds.forEach { pid ->
                        val contact = contactsById[pid]
                        val label = contact?.alias ?: "${pid.take(12)}… (Unpaired)"
                        Text(
                            text = "• $label",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (contact != null) cs.onSurface else KybercallAmber
                        )
                    }
                }

                if (addableContacts.isNotEmpty()) {
                    Text(
                        text = "Add Paired Contact",
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.secondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        addableContacts.take(5).forEach { candidate ->
                            OutlinedButton(
                                onClick = { onAddMember(candidate.peerId) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("  Add ${candidate.alias}")
                            }
                        }
                    }
                }

                Button(
                    onClick = onLeaveGroup,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = KybercallCrimson,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null)
                    Text("  Leave & Delete Group")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
private fun GroupMessageBubble(
    message: FfiGroupMessage,
    timeText: String,
    liveTransferProgress: FfiFileTransferProgress?,
    playbackState: VoicePlaybackState,
    voicePlayer: VoiceNotePlayer,
    onLoadAttachment: suspend (messageId: String) -> FfiChatAttachment?,
    onDownloadTransfer: (transferId: String) -> Unit,
    onOpenPhoto: (ImageBitmap) -> Unit,
    onOpenDocument: () -> Unit,
    onSaveToDevice: () -> Unit,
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
    val transferId = message.fileTransferId
    val effectiveTransferStatus = liveTransferProgress?.status ?: message.fileTransferStatus
    val isPendingChunked = transferId != null && effectiveTransferStatus != "completed"
    val sizeBytes = message.attachmentSize?.toLong() ?: 0L
    val isAudio = hasAttachment && !isPendingChunked && ChatAttachmentHelpers.isAudioMime(message.attachmentMime)
    val isInlineRenderableImage = hasAttachment &&
        !isPendingChunked &&
        ChatAttachmentHelpers.isImageMime(message.attachmentMime) &&
        sizeBytes <= ChatAttachmentHelpers.MAX_ATTACHMENT_BYTES.toLong()
    var loadedImage by remember(message.messageId) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(message.messageId, isInlineRenderableImage, effectiveTransferStatus) {
        if (isInlineRenderableImage && loadedImage == null) {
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
                .kybercallGlass(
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
            if (!isOutgoing) {
                Text(
                    text = message.senderAlias.ifBlank { message.senderPeerId.take(12) },
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isPendingChunked && transferId != null) {
                ChunkedFileOfferCard(
                    fileName = message.attachmentName.orEmpty(),
                    mimeType = message.attachmentMime,
                    totalBytes = sizeBytes,
                    transferStatus = effectiveTransferStatus ?: "offered",
                    previewJpeg = message.filePreviewJpeg,
                    liveProgress = liveTransferProgress,
                    onDownloadClick = { onDownloadTransfer(transferId) },
                )
            } else if (isAudio) {
                VoiceNoteBubbleContent(
                    messageId = message.messageId,
                    durationMs = message.voiceDurationMs?.toInt(),
                    fileSizeBytes = message.attachmentSize?.toLong(),
                    playbackState = playbackState,
                    voicePlayer = voicePlayer,
                    onLoadAttachment = onLoadAttachment,
                )
            } else if (isInlineRenderableImage) {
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
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = cs.primary)
                    }
                }
            } else if (hasAttachment) {
                CompletedDocumentCard(
                    fileName = message.attachmentName.orEmpty(),
                    sizeBytes = sizeBytes,
                    onOpenDocument = onOpenDocument,
                    onSaveToDevice = onSaveToDevice,
                )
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
                Text(text = timeText, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                if (isOutgoing) {
                    when (message.deliveryState) {
                        FfiChatDeliveryState.SENDING -> {
                            Icon(Icons.Default.Schedule, contentDescription = "Sending", tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                        }
                        FfiChatDeliveryState.SENT -> {
                            Icon(Icons.Default.Done, contentDescription = "Sent", tint = cs.secondary, modifier = Modifier.size(14.dp))
                        }
                        FfiChatDeliveryState.DELIVERED -> {
                            Icon(Icons.Default.DoneAll, contentDescription = "Delivered", tint = cs.primary, modifier = Modifier.size(14.dp))
                        }
                        FfiChatDeliveryState.FAILED -> {
                            Icon(Icons.Default.ErrorOutline, contentDescription = "Queued", tint = KybercallAmber, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(text = "Queued · Tap to retry", style = MaterialTheme.typography.labelSmall, color = KybercallAmber)
                        }
                    }
                }
            }
        }
    }
}
