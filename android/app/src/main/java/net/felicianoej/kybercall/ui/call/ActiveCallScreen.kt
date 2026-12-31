package net.felicianoej.kybercall.ui.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SpeakerPhone
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallEndpointCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import net.felicianoej.kybercall.CallWindowPolicy
import net.felicianoej.kybercall.logging.KybercallLog
import net.felicianoej.kybercall.media.VideoCallSettings
import net.felicianoej.kybercall.media.VideoFilterPreset
import net.felicianoej.kybercall.media.VideoResolutionPreset
import net.felicianoej.kybercall.telecom.displayLabel
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallCyan
import net.felicianoej.kybercall.ui.theme.KybercallEmerald
import net.felicianoej.kybercall.ui.theme.KybercallObsidian
import uniffi.kybercall_ffi.FfiCallNetworkMetrics
import uniffi.kybercall_ffi.FfiCallPhase
import uniffi.kybercall_ffi.FfiCallStateEvent
import uniffi.kybercall_ffi.FfiTrustState
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen E2EE Voice & Video Call screen.
 *
 * - Remote decrypted H.264 stream renders aspect-ratio-fitted onto a hardware-accelerated [TextureView].
 * - Keeps the display awake (`View.keepScreenOn` + Activity `FLAG_KEEP_SCREEN_ON`) during video calls
 *   on both caller and receiver so the screen never dims or auto-locks mid-conversation.
 * - Auto-hiding clean chrome fades out top & bottom controls after 4 seconds on active video calls
 *   and smoothly restores them on tap.
 * - Local draggable CameraX PiP is strictly clamped inside visible safe bounds with magnetic
 *   horizontal edge snapping and double-tap reset so it can never be lost off-screen or behind controls.
 * - Mid-call translucent Video Options panel adjusts resolution (`Auto`/`360p`/`480p`/`720p`/`1080p`),
 *   bitrate, hardware + software Exposure (EV), Tint, and Color Filters live without dropping the call.
 * - Red Hangup button invokes [onHangupImmediate] synchronously (CVE-2026-113380 mitigation).
 */
@Composable
fun ActiveCallScreen(
    callState: FfiCallStateEvent,
    metrics: FfiCallNetworkMetrics?,
    remoteVideoSize: Pair<Int, Int>,
    remoteFrameReceived: Boolean,
    videoSettings: VideoCallSettings,
    onUpdateVideoSettings: (VideoCallSettings, hardwareExposureSupported: Boolean) -> Unit,
    videoDiagnostics: () -> String,
    cameraAnalysisExecutor: Executor,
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
    val density = LocalDensity.current
    val hostView = LocalView.current

    val keepDisplayAwake = CallWindowPolicy.shouldKeepScreenOn(
        phase = callState.phase,
        withVideo = callState.withVideo,
        localVideoEnabled = callState.videoEnabled,
        remoteVideoEnabled = callState.remoteVideoEnabled,
    )
    DisposableEffect(hostView, keepDisplayAwake) {
        val previous = hostView.keepScreenOn
        hostView.keepScreenOn = keepDisplayAwake
        onDispose {
            hostView.keepScreenOn = previous
        }
    }

    var useFrontCamera by remember { mutableStateOf(true) }
    var showCryptoSheet by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }
    var showVideoOptions by remember { mutableStateOf(false) }
    var deviceRotation by remember { mutableIntStateOf(currentDisplayRotation(context)) }
    var attachedPreviewView by remember { mutableStateOf<PreviewView?>(null) }
    var hardwareExposureSupported by remember { mutableStateOf(false) }

    // Auto-hiding clean video chrome state
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    val bumpInteraction = {
        controlsVisible = true
        interactionTick += 1
    }

    LaunchedEffect(
        controlsVisible,
        interactionTick,
        callState.phase,
        callState.withVideo,
        showVideoOptions,
        showCryptoSheet,
        showAudioSheet,
    ) {
        if (!callState.withVideo || callState.phase != FfiCallPhase.ACTIVE) {
            controlsVisible = true
            return@LaunchedEffect
        }
        if (controlsVisible && !showVideoOptions && !showCryptoSheet && !showAudioSheet) {
            delay(4_000L)
            controlsVisible = false
        }
    }

    val hasCameraPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    val shouldRunCamera = callState.withVideo && callState.videoEnabled && hasCameraPermission

    // Non-Compose atomic refs so DisposableEffect.onDispose never mutates Compose state.
    val captureEnabled = remember { AtomicBoolean(true) }
    val boundProviderRef = remember { AtomicReference<ProcessCameraProvider?>(null) }
    val boundCameraRef = remember { AtomicReference<Camera?>(null) }
    val activePreviewRef = remember { AtomicReference<Preview?>(null) }
    val activeAnalysisRef = remember { AtomicReference<ImageAnalysis?>(null) }

    // Track physical phone orientation even when system auto-rotate is locked.
    DisposableEffect(context) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rot = when {
                    orientation in 45..134 -> Surface.ROTATION_270
                    orientation in 135..224 -> Surface.ROTATION_180
                    orientation in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                if (rot != deviceRotation) {
                    deviceRotation = rot
                    activePreviewRef.get()?.targetRotation = rot
                    activeAnalysisRef.get()?.targetRotation = rot
                }
            }
        }
        if (listener.canDetectOrientation()) {
            listener.enable()
        }
        onDispose {
            listener.disable()
        }
    }

    // Apply hardware CameraX exposure compensation live whenever exposureEv or camera changes.
    LaunchedEffect(videoSettings.exposureEv, boundCameraRef.get(), useFrontCamera, shouldRunCamera) {
        val cam = boundCameraRef.get()
        if (cam != null && shouldRunCamera) {
            val hwSupported = applyHardwareExposure(cam, videoSettings.exposureEv)
            if (hwSupported != hardwareExposureSupported) {
                hardwareExposureSupported = hwSupported
                onUpdateVideoSettings(videoSettings, hwSupported)
            }
        }
    }

    // Bind or cleanly unbind CameraX strictly when camera enablement, lens, capture target, or PreviewView changes.
    val captureLongEdge = videoSettings.resolution.captureLongEdge
    LaunchedEffect(shouldRunCamera, useFrontCamera, captureLongEdge, lifecycleOwner, attachedPreviewView) {
        val provider = runCatching { awaitCameraProvider(context) }.getOrNull() ?: return@LaunchedEffect
        boundProviderRef.set(provider)

        if (!shouldRunCamera) {
            captureEnabled.set(false)
            activeAnalysisRef.getAndSet(null)?.clearAnalyzer()
            activePreviewRef.set(null)
            boundCameraRef.set(null)
            runCatching { provider.unbindAll() }
            return@LaunchedEffect
        }

        val pv = attachedPreviewView ?: return@LaunchedEffect

        val desiredSelector = if (useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val selector = when {
            runCatching { provider.hasCamera(desiredSelector) }.getOrDefault(false) -> desiredSelector
            runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false) ->
                CameraSelector.DEFAULT_BACK_CAMERA
            runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false) ->
                CameraSelector.DEFAULT_FRONT_CAMERA
            else -> return@LaunchedEffect
        }

        val preview = Preview.Builder()
            .setTargetRotation(deviceRotation)
            .build()
            .also { it.surfaceProvider = pv.surfaceProvider }

        val targetCaptureSize = Size(captureLongEdge, (captureLongEdge * 3) / 4)
        val resolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    targetCaptureSize,
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        captureEnabled.set(true)
        val analysis = ImageAnalysis.Builder()
            .setTargetRotation(deviceRotation)
            .setResolutionSelector(resolutionSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { ia ->
                ia.setAnalyzer(cameraAnalysisExecutor) { image ->
                    if (captureEnabled.get()) {
                        onCameraFrame(image)
                    } else {
                        image.close()
                    }
                }
            }

        runCatching {
            activeAnalysisRef.getAndSet(null)?.clearAnalyzer()
            provider.unbindAll()
            val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            boundCameraRef.set(camera)
            activePreviewRef.set(preview)
            activeAnalysisRef.set(analysis)
            val hwSupported = applyHardwareExposure(camera, videoSettings.exposureEv)
            hardwareExposureSupported = hwSupported
            onUpdateVideoSettings(videoSettings, hwSupported)
            KybercallLog.i(
                "KybercallCall",
                "CameraX bound front=$useFrontCamera captureTarget=${targetCaptureSize.width}x${targetCaptureSize.height} hwExp=$hwSupported"
            )
        }.onFailure { err ->
            KybercallLog.e("KybercallCall", "CameraX bind failed", err)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            captureEnabled.set(false)
            activeAnalysisRef.getAndSet(null)?.clearAnalyzer()
            activePreviewRef.set(null)
            boundCameraRef.set(null)
            runCatching { boundProviderRef.getAndSet(null)?.unbindAll() }
            onDetachRemoteSurface()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(KybercallObsidian)
            .pointerInput(callState.withVideo) {
                detectTapGestures(
                    onTap = {
                        if (showVideoOptions) {
                            showVideoOptions = false
                            bumpInteraction()
                        } else if (callState.withVideo && callState.phase == FfiCallPhase.ACTIVE) {
                            controlsVisible = !controlsVisible
                            if (controlsVisible) interactionTick += 1
                        }
                    }
                )
            }
    ) {
        val screenWPx = with(density) { maxWidth.toPx() }
        val screenHPx = with(density) { maxHeight.toPx() }
        val pipWidthDp = 110.dp
        val pipHeightDp = 148.dp
        val pipWPx = with(density) { pipWidthDp.toPx() }
        val pipHPx = with(density) { pipHeightDp.toPx() }
        val marginPx = with(density) { 14.dp.toPx() }
        val topBoundPx = with(density) { (if (controlsVisible) 114.dp else 44.dp).toPx() }
        val bottomClearanceDp = when {
            showVideoOptions -> 320.dp
            controlsVisible -> 132.dp
            else -> 24.dp
        }
        val bottomBoundPx = (screenHPx - pipHPx - with(density) { bottomClearanceDp.toPx() })
            .coerceAtLeast(topBoundPx)
        val minXPx = marginPx
        val maxXPx = (screenWPx - pipWPx - marginPx).coerceAtLeast(minXPx)

        var pipInitialized by remember { mutableStateOf(false) }
        var pipTargetX by remember { mutableFloatStateOf(maxXPx) }
        var pipTargetY by remember { mutableFloatStateOf(topBoundPx) }
        var isDraggingPip by remember { mutableStateOf(false) }

        // Initialize PiP at top-right and keep strictly within dynamic safe bounds on resize/chrome change.
        LaunchedEffect(maxXPx, topBoundPx, bottomBoundPx) {
            if (!pipInitialized && maxXPx > 0f) {
                pipTargetX = maxXPx
                pipTargetY = topBoundPx
                pipInitialized = true
            } else {
                pipTargetX = pipTargetX.coerceIn(minXPx, maxXPx)
                pipTargetY = pipTargetY.coerceIn(topBoundPx, bottomBoundPx)
            }
        }

        val animatedPipX by animateFloatAsState(
            targetValue = pipTargetX.coerceIn(minXPx, maxXPx),
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "pipX"
        )
        val animatedPipY by animateFloatAsState(
            targetValue = pipTargetY.coerceIn(topBoundPx, bottomBoundPx),
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "pipY"
        )
        val renderPipX = if (isDraggingPip) pipTargetX.coerceIn(minXPx, maxXPx) else animatedPipX
        val renderPipY = if (isDraggingPip) pipTargetY.coerceIn(topBoundPx, bottomBoundPx) else animatedPipY

        // 1. Remote Hardware H.264 TextureView fitted cleanly to decoded aspect ratio
        if (callState.withVideo && callState.remoteVideoEnabled) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                val vidW = remoteVideoSize.first.coerceAtLeast(1).toFloat()
                val vidH = remoteVideoSize.second.coerceAtLeast(1).toFloat()
                val videoAspect = (vidW / vidH).coerceIn(0.4f, 2.5f)
                val containerW = maxWidth
                val containerH = maxHeight
                val containerAspect = (containerW.value / containerH.value.coerceAtLeast(1f))

                val (surfaceW, surfaceH) = if (videoAspect > containerAspect) {
                    containerW to (containerW / videoAspect)
                } else {
                    (containerH * videoAspect) to containerH
                }

                AndroidView(
                    modifier = Modifier.size(width = surfaceW, height = surfaceH),
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            isOpaque = true
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                private var surfaceRef: Surface? = null

                                override fun onSurfaceTextureAvailable(
                                    st: SurfaceTexture,
                                    width: Int,
                                    height: Int,
                                ) {
                                    val surface = Surface(st)
                                    surfaceRef = surface
                                    onAttachRemoteSurface(surface)
                                }

                                override fun onSurfaceTextureSizeChanged(
                                    st: SurfaceTexture,
                                    width: Int,
                                    height: Int,
                                ) = Unit

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    onDetachRemoteSurface()
                                    runCatching { surfaceRef?.release() }
                                    surfaceRef = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                        }
                    }
                )

                // Connecting / waiting overlay until the first remote H.264 frame paints
                if (!remoteFrameReceived) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = callState.peerAlias.take(1).uppercase(),
                                style = MaterialTheme.typography.headlineLarge,
                                color = KybercallEmerald
                            )
                        }
                        Text(
                            text = when (callState.phase) {
                                FfiCallPhase.DIALING -> "Dialing peer over Iroh QUIC…"
                                FfiCallPhase.RINGING -> "Ringing…"
                                FfiCallPhase.CONNECTING_MEDIA -> "Handshaking SFrame + MoQ…"
                                FfiCallPhase.ACTIVE -> "Waiting for encrypted video…"
                                FfiCallPhase.ENDING -> "Ending…"
                                else -> "Disconnected"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = KybercallCyan
                        )
                    }
                }
            }
        } else {
            // Voice-only or remote camera off centered avatar backdrop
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
                        color = KybercallEmerald
                    )
                }
                Text(callState.peerAlias, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Text(
                    text = when {
                        callState.phase == FfiCallPhase.ACTIVE && callState.withVideo && !callState.remoteVideoEnabled ->
                            "Peer turned camera off"
                        callState.phase == FfiCallPhase.DIALING -> "Dialing peer over Iroh QUIC…"
                        callState.phase == FfiCallPhase.RINGING -> "Ringing…"
                        callState.phase == FfiCallPhase.CONNECTING_MEDIA -> "Handshaking SFrame + MoQ…"
                        callState.phase == FfiCallPhase.ACTIVE -> "Encrypted Call Active"
                        callState.phase == FfiCallPhase.ENDING -> "Ending…"
                        else -> "Disconnected"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = KybercallCyan
                )
            }
        }

        // Minimal unobtrusive status dot when video controls are auto-hidden
        val trustColor = when (callState.trustState) {
            FfiTrustState.VERIFIED -> KybercallEmerald
            FfiTrustState.UNVERIFIED -> KybercallAmber
            FfiTrustState.IDENTITY_CHANGED -> KybercallCrimson
        }
        if (!controlsVisible && callState.withVideo) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 42.dp, start = 14.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable { bumpInteraction() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Icons.Default.Lock, contentDescription = "E2EE", tint = trustColor, modifier = Modifier.size(12.dp))
                if (callState.remoteAudioMuted) {
                    Icon(Icons.Default.MicOff, contentDescription = "Peer muted", tint = KybercallAmber, modifier = Modifier.size(12.dp))
                }
            }
        }

        // 2. Auto-hiding Top Scrim & E2EE Cryptographic Status Pill
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent))
                    )
                    .padding(top = 42.dp, start = 16.dp, end = 16.dp, bottom = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(callState.peerAlias, style = MaterialTheme.typography.titleMedium, color = Color.White)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .clickable {
                            bumpInteraction()
                            showCryptoSheet = true
                        }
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
                if (callState.remoteAudioMuted) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.MicOff, contentDescription = null, tint = KybercallAmber, modifier = Modifier.size(13.dp))
                        Text("Peer muted", style = MaterialTheme.typography.labelSmall, color = KybercallAmber)
                    }
                }
            }
        }

        // 3. Strictly screen-bounded, edge-snapping local CameraX PiP
        if (shouldRunCamera) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset { IntOffset(renderPipX.roundToInt(), renderPipY.roundToInt()) }
                    .size(width = pipWidthDp, height = pipHeightDp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(
                        width = 1.5.dp,
                        color = if (!videoSettings.isAutoDefault) KybercallEmerald.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.28f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .background(Color.Black)
                    .pointerInput(minXPx, maxXPx, topBoundPx, bottomBoundPx) {
                        detectDragGestures(
                            onDragStart = {
                                isDraggingPip = true
                                bumpInteraction()
                            },
                            onDragEnd = {
                                isDraggingPip = false
                                // Snap horizontally to the nearest safe screen edge so PiP never drifts awkwardly
                                val midX = (minXPx + maxXPx) / 2f
                                pipTargetX = if (pipTargetX < midX) minXPx else maxXPx
                                pipTargetY = pipTargetY.coerceIn(topBoundPx, bottomBoundPx)
                            },
                            onDragCancel = {
                                isDraggingPip = false
                                pipTargetX = pipTargetX.coerceIn(minXPx, maxXPx)
                                pipTargetY = pipTargetY.coerceIn(topBoundPx, bottomBoundPx)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                pipTargetX = (pipTargetX + dragAmount.x).coerceIn(minXPx, maxXPx)
                                pipTargetY = (pipTargetY + dragAmount.y).coerceIn(topBoundPx, bottomBoundPx)
                            }
                        )
                    }
                    .pointerInput(maxXPx, topBoundPx) {
                        detectTapGestures(
                            onDoubleTap = {
                                pipTargetX = maxXPx
                                pipTargetY = topBoundPx
                                bumpInteraction()
                            }
                        )
                    }
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                        }.also { attachedPreviewView = it }
                    },
                    onRelease = { view ->
                        if (attachedPreviewView === view) {
                            attachedPreviewView = null
                        }
                    }
                )

                // Subtle local visual feedback tint matching outgoing filter/tint settings
                val previewOverlayColor = previewFeedbackOverlay(videoSettings)
                if (previewOverlayColor != Color.Transparent) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(previewOverlayColor)
                    )
                }

                if (!videoSettings.isAutoDefault) {
                    Text(
                        text = buildString {
                            append(videoSettings.resolution.label)
                            if (videoSettings.filter != VideoFilterPreset.NONE) {
                                append(" · ").append(videoSettings.filter.label)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        // 4. Translucent Mid-Call Video Quality & Filter Options Panel (keeps live video visible above)
        AnimatedVisibility(
            visible = showVideoOptions && callState.withVideo,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
        ) {
            VideoOptionsOverlayPanel(
                settings = videoSettings,
                hardwareExposureSupported = hardwareExposureSupported,
                diagnostics = videoDiagnostics(),
                onUpdate = { next ->
                    bumpInteraction()
                    onUpdateVideoSettings(next, hardwareExposureSupported)
                },
                onResetAuto = {
                    bumpInteraction()
                    onUpdateVideoSettings(VideoCallSettings.AUTO_DEFAULT, hardwareExposureSupported)
                },
                onClose = {
                    showVideoOptions = false
                    bumpInteraction()
                }
            )
        }

        // 5. Auto-hiding Bottom Call Control Dock
        AnimatedVisibility(
            visible = controlsVisible && !showVideoOptions,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 22.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CallDockButton(
                    icon = if (callState.audioMuted) Icons.Default.MicOff else Icons.Default.Mic,
                    label = if (callState.audioMuted) "Unmute" else "Mute",
                    active = callState.audioMuted,
                    onClick = {
                        bumpInteraction()
                        onToggleMute(!callState.audioMuted)
                    }
                )
                if (callState.withVideo) {
                    CallDockButton(
                        icon = if (callState.videoEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                        label = if (callState.videoEnabled) "Cam" else "Cam Off",
                        active = !callState.videoEnabled,
                        onClick = {
                            bumpInteraction()
                            onToggleVideo(!callState.videoEnabled)
                        }
                    )
                    if (callState.videoEnabled) {
                        CallDockButton(
                            icon = Icons.Default.Cameraswitch,
                            label = "Flip",
                            active = false,
                            onClick = {
                                bumpInteraction()
                                useFrontCamera = !useFrontCamera
                            }
                        )
                    }
                    CallDockButton(
                        icon = Icons.Default.Tune,
                        label = if (videoSettings.isAutoDefault) "Auto" else videoSettings.resolution.label,
                        active = !videoSettings.isAutoDefault,
                        onClick = {
                            bumpInteraction()
                            showVideoOptions = true
                        }
                    )
                }
                CallDockButton(
                    icon = Icons.Default.SpeakerPhone,
                    label = currentEndpoint?.displayLabel()?.take(7) ?: "Audio",
                    active = false,
                    onClick = {
                        bumpInteraction()
                        showAudioSheet = true
                    }
                )
                // Hardened CVE-2026-113380 immediate hangup button
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = {
                            captureEnabled.set(false)
                            activeAnalysisRef.getAndSet(null)?.clearAnalyzer()
                            boundCameraRef.set(null)
                            runCatching { boundProviderRef.getAndSet(null)?.unbindAll() }
                            onHangupImmediate()
                        },
                        modifier = Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(KybercallCrimson)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CallEnd,
                            contentDescription = "Hangup Immediately",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("End", style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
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
                        color = KybercallEmerald
                    )
                    if (metrics != null) {
                        Text(
                            text = "Audio TX/RX: ${metrics.audioTxFrames} / ${metrics.audioRxFrames}\n" +
                                "Video TX/RX: ${metrics.videoTxFrames} / ${metrics.videoRxFrames}\n" +
                                "Remote Video: ${remoteVideoSize.first}×${remoteVideoSize.second}\n" +
                                "Codec: ${videoDiagnostics()}\n" +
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
                                    color = if (isSelected) KybercallEmerald else MaterialTheme.colorScheme.onSurface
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
private fun VideoOptionsOverlayPanel(
    settings: VideoCallSettings,
    hardwareExposureSupported: Boolean,
    diagnostics: String,
    onUpdate: (VideoCallSettings) -> Unit,
    onResetAuto: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
            .background(Color(0xE80A1016))
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            )
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "Video Quality & Filters",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White
                )
                Text(
                    text = if (settings.isAutoDefault) "Auto (Default) · Live adjustments" else "${settings.resolution.label} · ${settings.effectiveBitrateKbps} kbps",
                    style = MaterialTheme.typography.labelSmall,
                    color = KybercallEmerald
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!settings.isAutoDefault) {
                    TextButton(onClick = onResetAuto) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = KybercallCyan)
                        Text(" Auto", color = KybercallCyan)
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                }
            }
        }

        // Resolution presets
        Text("Resolution", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VideoResolutionPreset.entries.forEach { preset ->
                FilterChip(
                    selected = settings.resolution == preset,
                    onClick = {
                        onUpdate(settings.copy(resolution = preset, customBitrateKbps = null))
                    },
                    label = { Text(preset.label) }
                )
            }
        }

        // Target Bitrate slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Quality / Bitrate", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
            Text(
                text = if (settings.customBitrateKbps == null) {
                    "Auto (${settings.effectiveBitrateKbps} kbps)"
                } else {
                    "${settings.effectiveBitrateKbps} kbps"
                },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = KybercallCyan
            )
        }
        Slider(
            value = settings.effectiveBitrateKbps.toFloat(),
            onValueChange = { kbps ->
                val rounded = ((kbps / 100f).roundToInt() * 100).coerceIn(400, 5_000)
                onUpdate(settings.copy(customBitrateKbps = rounded))
            },
            valueRange = 400f..5_000f,
            colors = SliderDefaults.colors(thumbColor = KybercallEmerald, activeTrackColor = KybercallEmerald)
        )

        // Exposure EV slider (drives hardware CameraX sensor when available + software LUT fallback)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (hardwareExposureSupported) "Exposure (Hardware Sensor)" else "Exposure (Software)",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.8f)
            )
            Text(
                text = String.format(Locale.US, "%+.1f EV", settings.exposureEv),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = KybercallAmber
            )
        }
        Slider(
            value = settings.exposureEv,
            onValueChange = { ev ->
                val snapped = (ev * 10f).roundToInt() / 10f
                onUpdate(settings.copy(exposureEv = if (abs(snapped) < 0.08f) 0f else snapped))
            },
            valueRange = -2.0f..2.0f,
            colors = SliderDefaults.colors(thumbColor = KybercallAmber, activeTrackColor = KybercallAmber)
        )

        // Color Filter presets
        Text("Color Filter", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VideoFilterPreset.entries.forEach { preset ->
                FilterChip(
                    selected = settings.filter == preset,
                    onClick = { onUpdate(settings.copy(filter = preset)) },
                    label = { Text(preset.label) }
                )
            }
        }

        // Cool <-> Warm Tint slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Tint (Cool ↔ Warm)", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
            Text(
                text = when {
                    settings.tintShift > 0.05f -> "+${(settings.tintShift * 100).roundToInt()}% Warm"
                    settings.tintShift < -0.05f -> "${(settings.tintShift * 100).roundToInt()}% Cool"
                    else -> "Neutral"
                },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = KybercallCyan
            )
        }
        Slider(
            value = settings.tintShift,
            onValueChange = { shift ->
                val snapped = (shift * 20f).roundToInt() / 20f
                onUpdate(settings.copy(tintShift = if (abs(snapped) < 0.04f) 0f else snapped))
            },
            valueRange = -1.0f..1.0f,
            colors = SliderDefaults.colors(thumbColor = KybercallCyan, activeTrackColor = KybercallCyan)
        )

        Text(
            text = diagnostics,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = Color.White.copy(alpha = 0.55f)
        )
    }
}

private fun applyHardwareExposure(camera: Camera, exposureEv: Float): Boolean {
    val state = camera.cameraInfo.exposureState
    if (!state.isExposureCompensationSupported) return false
    val range = state.exposureCompensationRange
    val step = state.exposureCompensationStep.toFloat()
    if (step <= 0f || range.upper <= range.lower) return false
    val desiredIndex = (exposureEv / step).roundToInt().coerceIn(range.lower, range.upper)
    runCatching { camera.cameraControl.setExposureCompensationIndex(desiredIndex) }
    return true
}

private fun previewFeedbackOverlay(settings: VideoCallSettings): Color {
    return when {
        settings.filter == VideoFilterPreset.MONO -> Color(0x2894A3B8)
        settings.filter == VideoFilterPreset.WARM || settings.tintShift > 0.15f ->
            Color(0xFFF59E0B).copy(alpha = (0.08f + abs(settings.tintShift) * 0.12f).coerceAtMost(0.22f))
        settings.filter == VideoFilterPreset.COOL || settings.tintShift < -0.15f ->
            Color(0xFF38BDF8).copy(alpha = (0.08f + abs(settings.tintShift) * 0.12f).coerceAtMost(0.22f))
        settings.filter == VideoFilterPreset.LOW_LIGHT -> Color(0x18FFFFFF)
        else -> Color.Transparent
    }
}

internal fun currentDisplayRotation(context: Context): Int {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }
    }.getOrDefault(Surface.ROTATION_0)
}

internal suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    if (cont.isActive) cont.resume(future.get())
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(t)
                }
            },
            ContextCompat.getMainExecutor(context)
        )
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
                .size(50.dp)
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
