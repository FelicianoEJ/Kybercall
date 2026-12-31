package net.felicianoej.kybercall.ui.call

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import net.felicianoej.kybercall.media.VideoCallPipeline
import net.felicianoej.kybercall.ui.theme.KybercallCyan
import net.felicianoej.kybercall.ui.theme.KybercallEmerald
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Single-device zero-network diagnostic screen verifying CameraX -> upright rotated hardware
 * MediaCodec H.264 encoder -> MediaCodec H.264 decoder -> aspect-fitted TextureView loopback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoopbackDiagnosticScreen(
    cameraAnalysisExecutor: Executor,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasCamera = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    var useFrontCamera by remember { mutableStateOf(true) }
    var deviceRotation by remember { mutableIntStateOf(currentDisplayRotation(context)) }
    var attachedPreviewView by remember { mutableStateOf<PreviewView?>(null) }
    var encodedFrames by remember { mutableLongStateOf(0L) }
    var keyframes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(0L) }
    var decodedSize by remember {
        mutableStateOf(VideoCallPipeline.DEFAULT_SHORT_EDGE to VideoCallPipeline.DEFAULT_LONG_EDGE)
    }

    val alive = remember { AtomicBoolean(true) }
    val boundProviderRef = remember { AtomicReference<ProcessCameraProvider?>(null) }
    val activePreviewRef = remember { AtomicReference<Preview?>(null) }
    val activeAnalysisRef = remember { AtomicReference<ImageAnalysis?>(null) }

    val pipelineHolder = remember { arrayOfNulls<VideoCallPipeline>(1) }
    val pipeline = remember {
        VideoCallPipeline(
            onRemoteVideoSizeChanged = { w, h -> decodedSize = w to h },
            onEncodedVideoFrame = { bytes, tsMs, isKey ->
                encodedFrames += 1
                if (isKey) keyframes += 1
                totalBytes += bytes.size
                pipelineHolder[0]?.decodeRemoteFrame(bytes, tsMs)
            }
        ).also {
            pipelineHolder[0] = it
            it.startEncoder()
        }
    }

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
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }

    LaunchedEffect(hasCamera, useFrontCamera, lifecycleOwner, attachedPreviewView) {
        if (!hasCamera) return@LaunchedEffect
        val pv = attachedPreviewView ?: return@LaunchedEffect
        val provider = runCatching { awaitCameraProvider(context) }.getOrNull() ?: return@LaunchedEffect
        boundProviderRef.set(provider)

        val preferred = if (useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val selector = if (runCatching { provider.hasCamera(preferred) }.getOrDefault(false)) {
            preferred
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        val preview = Preview.Builder()
            .setTargetRotation(deviceRotation)
            .build()
            .also { it.surfaceProvider = pv.surfaceProvider }
        val analysis = ImageAnalysis.Builder()
            .setTargetRotation(deviceRotation)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { ia ->
                ia.setAnalyzer(cameraAnalysisExecutor) { image ->
                    if (alive.get()) pipeline.encodeCameraFrame(image) else image.close()
                }
            }

        runCatching {
            activeAnalysisRef.getAndSet(null)?.clearAnalyzer()
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            activePreviewRef.set(preview)
            activeAnalysisRef.set(analysis)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            alive.set(false)
            activeAnalysisRef.getAndSet(null)?.clearAnalyzer()
            activePreviewRef.set(null)
            runCatching { boundProviderRef.getAndSet(null)?.unbindAll() }
            pipeline.stopImmediate()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hardware H.264 Loopback Test") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (hasCamera) {
                        IconButton(onClick = { useFrontCamera = !useFrontCamera }) {
                            Icon(Icons.Default.Cameraswitch, contentDescription = "Flip Camera", tint = KybercallCyan)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Frames: $encodedFrames (IDR: $keyframes) · ${totalBytes / 1024} KB · ${decodedSize.first}×${decodedSize.second}",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelMedium,
                color = KybercallEmerald
            )
            Text(
                text = pipeline.diagnosticsSummary(),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!hasCamera) {
                Text(
                    text = "Grant Camera permission to run the local H.264 MediaCodec loopback test.",
                    color = KybercallCyan
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black)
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
                                if (attachedPreviewView === view) attachedPreviewView = null
                            }
                        )
                        Text(
                            text = "CameraX Input",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp)
                        )
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        val aspect = (decodedSize.first.toFloat() / decodedSize.second.coerceAtLeast(1).toFloat())
                            .coerceIn(0.4f, 2.5f)
                        val containerAspect = maxWidth.value / maxHeight.value.coerceAtLeast(1f)
                        val (w, h) = if (aspect > containerAspect) {
                            maxWidth to (maxWidth / aspect)
                        } else {
                            (maxHeight * aspect) to maxHeight
                        }

                        AndroidView(
                            modifier = Modifier.size(width = w, height = h),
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
                                            val s = Surface(st)
                                            surfaceRef = s
                                            pipeline.attachRemoteSurface(s)
                                        }

                                        override fun onSurfaceTextureSizeChanged(
                                            st: SurfaceTexture,
                                            width: Int,
                                            height: Int,
                                        ) = Unit

                                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                            pipeline.detachRemoteSurface()
                                            runCatching { surfaceRef?.release() }
                                            surfaceRef = null
                                            return true
                                        }

                                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                    }
                                }
                            }
                        )
                        Text(
                            text = "Decoded H.264 Output",
                            style = MaterialTheme.typography.labelSmall,
                            color = KybercallEmerald,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}
