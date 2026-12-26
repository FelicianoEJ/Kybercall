package org.scytale.app.ui.call

import android.Manifest
import android.content.pm.PackageManager
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.SpeakerPhone
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallEndpointCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.scytale.app.telecom.displayLabel
import org.scytale.app.ui.theme.ScytaleAmber
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleCyan
import org.scytale.app.ui.theme.ScytaleEmerald
import org.scytale.app.ui.theme.ScytaleObsidian
import uniffi.scytale_ffi.FfiCallNetworkMetrics
import uniffi.scytale_ffi.FfiCallPhase
import uniffi.scytale_ffi.FfiCallStateEvent
import uniffi.scytale_ffi.FfiTrustState
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Full-screen E2EE Voice & Video Call screen.
 *
 * - Remote decrypted H.264 stream renders directly onto a hardware [SurfaceView].
 * - Local CameraX preview floats in a draggable rounded Picture-in-Picture window and feeds
 *   `ImageAnalysis` frames into the hardware H.264 encoder -> SFrame -> MoQ pipeline.
 * - Red Hangup button invokes [onHangupImmediate] synchronously (CVE-2026-113380 mitigation).
 */
@Composable
fun ActiveCallScreen(
    callState: FfiCallStateEvent,
    metrics: FfiCallNetworkMetrics?,
    currentEndpoint: CallEndpointCompat?,
    availableEndpoints: List<CallEndpointCompat>,
    onToggleMute: (Boolean) -> Unit,
    onToggleVideo: (Boolean) -> Unit,
    onSelectEndpoint: (CallEndpointCompat) -> Unit,
    onRotateSframeKeys: () -> Unit,
    onOpenSafetyNumber: (peerId: String) -> Unit,
    onAttachRemoteSurface: (Surface) -> Unit,
    onDetachRemoteSurface: () -> Unit,
    onCameraFrame: (ImageProxy) -> Unit,
    onHangupImmediate: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var useFrontCamera by remember { mutableStateOf(true) }
    var showCryptoSheet by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }

    var pipOffsetX by remember { mutableFloatStateOf(0f) }
    var pipOffsetY by remember { mutableFloatStateOf(0f) }

    val hasCameraPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose {
            onDetachRemoteSurface()
            cameraExecutor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ScytaleObsidian)
    ) {
        // 1. Remote Hardware H.264 Surface (when video is active)
        if (callState.withVideo && callState.remoteVideoEnabled) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                onAttachRemoteSurface(holder.surface)
                            }

                            override fun surfaceChanged(
                                holder: SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int,
                            ) = Unit

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                onDetachRemoteSurface()
                            }
                        })
                    }
                }
            )
        } else {
            // Voice-only / remote camera off centered avatar backdrop
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(104.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = callState.peerAlias.take(1).uppercase(),
                        style = MaterialTheme.typography.headlineLarge,
                        color = ScytaleEmerald
                    )
                }
                Text(callState.peerAlias, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Text(
                    text = when (callState.phase) {
                        FfiCallPhase.DIALING -> "Dialing peer over Iroh QUIC…"
                        FfiCallPhase.RINGING -> "Ringing…"
                        FfiCallPhase.CONNECTING_MEDIA -> "Handshaking SFrame + MoQ…"
                        FfiCallPhase.ACTIVE -> "Encrypted Call Active"
                        FfiCallPhase.ENDING -> "Ending…"
                        FfiCallPhase.IDLE -> "Disconnected"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScytaleCyan
                )
            }
        }

        // 2. Top scrim & E2EE cryptographic status pill
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent))
                )
                .padding(top = 42.dp, start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(callState.peerAlias, style = MaterialTheme.typography.titleMedium, color = Color.White)
            val trustColor = when (callState.trustState) {
                FfiTrustState.VERIFIED -> ScytaleEmerald
                FfiTrustState.UNVERIFIED -> ScytaleAmber
                FfiTrustState.IDENTITY_CHANGED -> ScytaleCrimson
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable { showCryptoSheet = true }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = trustColor, modifier = Modifier.size(15.dp))
                Text(
                    text = "PQXDH + SFrame #${metrics?.sframeTxKeyId ?: 1UL} · ${
                        if (callState.trustState == FfiTrustState.VERIFIED) "Verified" else "Tap to Inspect"
                    }",
                    style = MaterialTheme.typography.labelSmall,
                    color = trustColor
                )
            }
        }

        // 3. Local draggable CameraX preview & H.264 frame capture
        if (callState.withVideo && callState.videoEnabled && hasCameraPermission) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 112.dp, end = 16.dp)
                    .offset { IntOffset(pipOffsetX.roundToInt(), pipOffsetY.roundToInt()) }
                    .size(width = 118.dp, height = 162.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black)
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            pipOffsetX += dragAmount.x
                            pipOffsetY += dragAmount.y
                        }
                    }
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx -> PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } },
                    update = { previewView ->
                        val providerFuture = ProcessCameraProvider.getInstance(context)
                        providerFuture.addListener({
                            val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { ia ->
                                    ia.setAnalyzer(cameraExecutor) { image ->
                                        onCameraFrame(image)
                                    }
                                }
                            val selector = if (useFrontCamera) {
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            } else {
                                CameraSelector.DEFAULT_BACK_CAMERA
                            }
                            runCatching {
                                provider.unbindAll()
                                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                            }
                        }, ContextCompat.getMainExecutor(context))
                    }
                )
            }
        }

        // 4. Bottom Call Control Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))
                )
                .padding(horizontal = 16.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CallDockButton(
                icon = if (callState.audioMuted) Icons.Default.MicOff else Icons.Default.Mic,
                label = if (callState.audioMuted) "Unmute" else "Mute",
                active = callState.audioMuted,
                onClick = { onToggleMute(!callState.audioMuted) }
            )
            CallDockButton(
                icon = if (callState.videoEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                label = if (callState.videoEnabled) "Cam On" else "Cam Off",
                active = !callState.videoEnabled,
                onClick = { onToggleVideo(!callState.videoEnabled) }
            )
            if (callState.withVideo && callState.videoEnabled) {
                CallDockButton(
                    icon = Icons.Default.Cameraswitch,
                    label = "Flip",
                    active = false,
                    onClick = { useFrontCamera = !useFrontCamera }
                )
            }
            CallDockButton(
                icon = Icons.Default.SpeakerPhone,
                label = currentEndpoint?.displayLabel()?.take(8) ?: "Audio",
                active = false,
                onClick = { showAudioSheet = true }
            )
            // Hardened CVE-2026-113380 immediate hangup button
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(
                    onClick = onHangupImmediate,
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(ScytaleCrimson)
                ) {
                    Icon(
                        imageVector = Icons.Default.CallEnd,
                        contentDescription = "Hangup Immediately",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("End", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
    }

    if (showCryptoSheet) {
        AlertDialog(
            onDismissRequest = { showCryptoSheet = false },
            title = { Text("Cryptographic & Transport Inspector") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Signaling: Signal Protocol PQXDH (Kyber-1024) + Double Ratchet")
                    Text("Media E2EE: RFC 9605 SFrame (AES-256-GCM-SHA512-128)")
                    Text("Transport: ${metrics?.transportPath ?: "Iroh QUIC + moq-lite-07"}")
                    Text(
                        text = "Active SFrame TX Key ID: #${metrics?.sframeTxKeyId ?: 1UL}",
                        fontFamily = FontFamily.Monospace,
                        color = ScytaleEmerald
                    )
                    if (metrics != null) {
                        Text(
                            text = "Audio TX/RX: ${metrics.audioTxFrames} / ${metrics.audioRxFrames}\n" +
                                "Video TX/RX: ${metrics.videoTxFrames} / ${metrics.videoRxFrames}\n" +
                                "Dropped Forged/Replayed Frames: ${metrics.sframeDecryptFailures}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Button(
                        onClick = {
                            onRotateSframeKeys()
                            showCryptoSheet = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Key, contentDescription = null)
                        Text("  Rotate SFrame Media Key Now")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showCryptoSheet = false
                    onOpenSafetyNumber(callState.peerId)
                }) { Text("Safety Number") }
            },
            dismissButton = {
                TextButton(onClick = { showCryptoSheet = false }) { Text("Close") }
            }
        )
    }

    if (showAudioSheet) {
        AlertDialog(
            onDismissRequest = { showAudioSheet = false },
            title = { Text("Core-Telecom Audio Route") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (availableEndpoints.isEmpty()) {
                        Text("System Telecom endpoints will appear once active audio routing initializes.")
                    } else {
                        availableEndpoints.forEach { ep ->
                            val isSelected = ep.identifier == currentEndpoint?.identifier
                            TextButton(
                                onClick = {
                                    onSelectEndpoint(ep)
                                    showAudioSheet = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (isSelected) "● ${ep.displayLabel()}" else ep.displayLabel(),
                                    color = if (isSelected) ScytaleEmerald else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioSheet = false }) { Text("Done") }
            }
        )
    }
}

@Composable
private fun CallDockButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color.White.copy(alpha = 0.16f))
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) Color.Black else Color.White
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}
