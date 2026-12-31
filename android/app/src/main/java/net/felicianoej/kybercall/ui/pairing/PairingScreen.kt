package net.felicianoej.kybercall.ui.pairing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.felicianoej.kybercall.ui.components.CameraQrScanner
import net.felicianoej.kybercall.ui.components.QrCodeUtils
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallCyan
import net.felicianoej.kybercall.ui.theme.KybercallEmerald
import uniffi.kybercall_ffi.FfiContactInfo
import uniffi.kybercall_ffi.FfiLocalIdentity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
    localIdentity: FfiLocalIdentity? = null,
    initialImportUri: String? = null,
    onExportCard: suspend (compact: Boolean) -> Result<String>,
    onImportCard: suspend (uri: String, alias: String?) -> Result<FfiContactInfo>,
    onPairedSuccess: (FfiContactInfo) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(if (initialImportUri.isNullOrBlank()) 0 else 1) }
    var compactMode by remember { mutableStateOf(false) }
    var cardUri by remember { mutableStateOf("") }
    var manualUri by remember { mutableStateOf(initialImportUri.orEmpty()) }
    var aliasOverride by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    LaunchedEffect(compactMode) {
        onExportCard(compactMode)
            .onSuccess {
                cardUri = it
                isError = false
            }
            .onFailure {
                statusText = it.message
                isError = true
            }
    }

    val qrBitmap = remember(cardUri) {
        if (cardUri.isNotBlank()) QrCodeUtils.encodeTextToBitmap(cardUri, 840) else null
    }

    val glass = net.felicianoej.kybercall.ui.theme.LocalKybercallGlassStyle.current

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                colors = net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors(),
                title = { Text("Serverless Peer Pairing") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(
                selectedTabIndex = tab,
                containerColor = when {
                    glass.isPitchBlackOled -> Color.Black
                    glass.enabled -> glass.barFill.copy(alpha = glass.barFill.alpha * 0.72f)
                    else -> MaterialTheme.colorScheme.surface
                }
            ) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("My Contact Card") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Scan / Import") })
            }

            if (tab == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Elevated Contact Card container framing identity + crisp high-contrast QR
                    net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                val name = localIdentity?.displayName?.ifBlank { "My Device" } ?: "My Device"
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(KybercallEmerald.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = name.take(1).uppercase(),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = KybercallEmerald
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val peerId = localIdentity?.peerId.orEmpty()
                                    val shortPeer = if (peerId.length > 18) {
                                        "${peerId.take(10)}…${peerId.takeLast(6)}"
                                    } else {
                                        peerId
                                    }
                                    Text(
                                        text = shortPeer.ifBlank { "Signal PQXDH Identity" },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = if (compactMode) "Compact" else "PQXDH",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (compactMode) KybercallCyan else KybercallEmerald,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            (if (compactMode) KybercallCyan else KybercallEmerald).copy(alpha = 0.14f)
                                        )
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.92f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.White)
                                    .padding(14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (qrBitmap != null) {
                                    Image(
                                        bitmap = qrBitmap.asImageBitmap(),
                                        contentDescription = "Kybercall Contact Card QR",
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text("Generating QR…", color = Color.Black)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("Kybercall Contact Card", cardUri))
                                        statusText = "Copied kybercall:// pairing URI"
                                        isError = false
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.size(8.dp))
                                    Text("Copy URI")
                                }
                                Button(
                                    onClick = {
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, cardUri)
                                        }
                                        context.startActivity(Intent.createChooser(share, "Share Kybercall Contact Card"))
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.size(8.dp))
                                    Text("Share")
                                }
                            }
                        }
                    }

                    // Compact vs Full-Offline toggle card
                    net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = if (compactMode) "Compact QR (Smaller Code)" else "Full Offline PQXDH Card",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (compactMode) {
                                        "Smaller QR for quick scanning; fetches Kyber-1024 prekey on first connect."
                                    } else {
                                        "Embeds full post-quantum Kyber-1024 prekey + relay hints for instant offline pairing."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = compactMode, onCheckedChange = { compactMode = it })
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CameraQrScanner(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        hint = "Scan peer's Kybercall Contact Card QR",
                        onQrDecoded = { qr ->
                            manualUri = qr.text
                            scope.launch {
                                onImportCard(qr.text, aliasOverride.ifBlank { null })
                                    .onSuccess { onPairedSuccess(it) }
                                    .onFailure {
                                        statusText = it.message ?: "Invalid Contact Card"
                                        isError = true
                                    }
                            }
                        }
                    )

                    OutlinedTextField(
                        value = manualUri,
                        onValueChange = { manualUri = it },
                        label = { Text("Paste kybercall://pair?... URI") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = aliasOverride,
                        onValueChange = { aliasOverride = it },
                        label = { Text("Optional Local Nickname") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = {
                            scope.launch {
                                onImportCard(manualUri, aliasOverride.ifBlank { null })
                                    .onSuccess { onPairedSuccess(it) }
                                    .onFailure {
                                        statusText = it.message ?: "Failed to import Contact Card"
                                        isError = true
                                    }
                            }
                        },
                        enabled = manualUri.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Import & Initialize PQXDH Session")
                    }
                }
            }

            if (statusText != null) {
                Text(
                    text = statusText!!,
                    color = if (isError) KybercallCrimson else KybercallEmerald,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
        }
    }
}
