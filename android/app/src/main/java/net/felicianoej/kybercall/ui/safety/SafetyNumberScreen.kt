package net.felicianoej.kybercall.ui.safety

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.felicianoej.kybercall.ui.components.CameraQrScanner
import net.felicianoej.kybercall.ui.components.QrCodeUtils
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallEmerald
import uniffi.kybercall_ffi.FfiSafetyNumberInfo
import uniffi.kybercall_ffi.FfiTrustState

/**
 * Official 60-digit + binary scannable QR Signal Safety Number verification screen.
 * Protected with `FLAG_SECURE` so screenshots/screen-recordings cannot capture verification codes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafetyNumberScreen(
    peerId: String,
    peerAlias: String,
    onLoadSafetyNumber: suspend (String) -> Result<FfiSafetyNumberInfo>,
    onVerifyQr: suspend (String, ByteArray) -> Result<Boolean>,
    onMarkVerified: suspend (String, Boolean) -> Result<Unit>,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Prevent screenshots while viewing cryptographic Safety Numbers.
    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    var info by remember { mutableStateOf<FfiSafetyNumberInfo?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            onLoadSafetyNumber(peerId)
                .onSuccess { info = it }
                .onFailure {
                    message = it.message ?: "Unable to compute Safety Number"
                    isError = true
                }
        }
    }

    LaunchedEffect(peerId) { reload() }

    val qrBitmap = remember(info?.scannableBytes) {
        info?.scannableBytes?.let { QrCodeUtils.encodeBytesToBitmap(it, 680) }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                colors = net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors(),
                title = { Text("Verify Safety Number") },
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
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val trust = info?.trustState ?: FfiTrustState.UNVERIFIED
            val (trustLabel, trustColor) = when (trust) {
                FfiTrustState.VERIFIED -> "Verified with $peerAlias" to MaterialTheme.colorScheme.primary
                FfiTrustState.UNVERIFIED -> "Unverified — Compare in person or scan QR" to KybercallAmber
                FfiTrustState.IDENTITY_CHANGED -> "Identity Key Changed — Calls blocked!" to KybercallCrimson
            }

            net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (trust == FfiTrustState.IDENTITY_CHANGED) {
                            Icons.Default.Warning
                        } else {
                            Icons.Default.VerifiedUser
                        },
                        contentDescription = null,
                        tint = trustColor
                    )
                    Text(trustLabel, style = MaterialTheme.typography.titleMedium, color = trustColor)
                }
            }

            if (scanning) {
                CameraQrScanner(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp),
                    hint = "Scan $peerAlias's Safety Number QR",
                    onQrDecoded = { decoded ->
                        scanning = false
                        scope.launch {
                            onVerifyQr(peerId, decoded.rawIsoBytes)
                                .onSuccess { matched ->
                                    if (matched) {
                                        message = "Safety Numbers MATCH! Cryptographic identity verified."
                                        isError = false
                                        reload()
                                    } else {
                                        message = "MISMATCH! Scanned QR does not match $peerAlias's Signal key."
                                        isError = true
                                    }
                                }
                                .onFailure {
                                    message = it.message ?: "QR verification failed"
                                    isError = true
                                }
                        }
                    }
                )
                OutlinedButton(onClick = { scanning = false }, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel Scanner")
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.68f)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White)
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Signal Safety Number QR",
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("Loading…", color = Color.Black)
                    }
                }

                // 60-digit numeric Safety Number grid (3 lines × 4 groups of 5 digits)
                val groups = remember(info?.digits) {
                    info?.digits?.chunked(5).orEmpty()
                }
                if (groups.size == 12) {
                    net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                        shape = RoundedCornerShape(16.dp),
                        elevated = true,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            groups.chunked(4).forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    row.forEach { block ->
                                        Text(
                                            text = block,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 18.sp,
                                            textAlign = TextAlign.Center,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = { scanning = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                    Text("  Scan Peer's Safety Number QR")
                }
            }

            // Manual verified toggle for verbal/out-of-band digit verification
            net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                shape = RoundedCornerShape(14.dp),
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
                        Text("Mark as Verified", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Toggle on after confirming all 60 digits match $peerAlias's device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = trust == FfiTrustState.VERIFIED,
                        onCheckedChange = { checked ->
                            scope.launch {
                                onMarkVerified(peerId, checked)
                                    .onSuccess { reload() }
                                    .onFailure {
                                        message = it.message
                                        isError = true
                                    }
                            }
                        }
                    )
                }
            }

            if (message != null) {
                Text(
                    text = message!!,
                    color = if (isError) KybercallCrimson else KybercallEmerald,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
