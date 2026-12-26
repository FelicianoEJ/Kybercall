package org.scytale.app.ui.pairing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.scytale.app.ui.components.CameraQrScanner
import org.scytale.app.ui.components.QrCodeUtils
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleEmerald
import uniffi.scytale_ffi.FfiContactInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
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
        if (cardUri.isNotBlank()) QrCodeUtils.encodeTextToBitmap(cardUri, 760) else null
    }

    Scaffold(
        topBar = {
            TopAppBar(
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
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("My Contact Card") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Scan / Import") })
            }

            if (tab == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = if (compactMode) "Compact QR (Smaller Code)" else "Full Offline PQXDH Card (Kyber-1024)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (compactMode) {
                                    "Omits Kyber1024 prekey for fast scanning; fetches prekey on first connect."
                                } else {
                                    "Embeds full post-quantum Kyber-1024 prekey + optional relay hints for instant offline session bootstrap."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = compactMode, onCheckedChange = { compactMode = it })
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.84f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White)
                            .padding(14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Scytale Contact Card QR",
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
                                cm.setPrimaryClip(ClipData.newPlainText("Scytale Contact Card", cardUri))
                                statusText = "Copied scytale:// pairing URI"
                                isError = false
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null)
                            Spacer(modifier = Modifier.padding(4.dp))
                            Text("Copy URI")
                        }
                        Button(
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, cardUri)
                                }
                                context.startActivity(Intent.createChooser(share, "Share Scytale Contact Card"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null)
                            Spacer(modifier = Modifier.padding(4.dp))
                            Text("Share Link")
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
                        hint = "Scan peer's Scytale Contact Card QR",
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
                        label = { Text("Paste scytale://pair?... URI") },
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
                            .height(50.dp)
                    ) {
                        Text("Import & Initialize PQXDH Session")
                    }
                }
            }

            if (statusText != null) {
                Text(
                    text = statusText!!,
                    color = if (isError) ScytaleCrimson else ScytaleEmerald,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
        }
    }
}
