package org.scytale.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.scytale.app.bridge.ScytaleRepository
import org.scytale.app.telecom.ScytaleMessageNotifier
import org.scytale.app.ui.call.ActiveCallScreen
import org.scytale.app.ui.call.LoopbackDiagnosticScreen
import org.scytale.app.ui.chat.ChatScreen
import org.scytale.app.ui.contacts.ContactsScreen
import org.scytale.app.ui.network.NetworkConnectionsScreen
import org.scytale.app.ui.onboarding.OnboardingScreen
import org.scytale.app.ui.pairing.PairingScreen
import org.scytale.app.ui.safety.SafetyNumberScreen
import org.scytale.app.ui.settings.AppearanceScreen
import org.scytale.app.ui.settings.DeveloperLogsScreen
import org.scytale.app.ui.settings.SettingsScreen
import org.scytale.app.ui.theme.ScytaleBackdropBox
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleTheme
import org.scytale.app.ui.theme.SurfaceMode
import uniffi.scytale_ffi.FfiCallPhase
import uniffi.scytale_ffi.scytaleVersion

/**
 * Deep-link target parsed from `scytale://pair?...`, `scytale-net://profile?...`,
 * or incoming encrypted chat notification taps.
 */
sealed class ScytaleDeepLink {
    data class ContactPairing(val uri: String) : ScytaleDeepLink()
    data class NetworkProfileImport(val uri: String) : ScytaleDeepLink()
    data class OpenChat(val peerId: String) : ScytaleDeepLink()
}

object ScytaleDeepLinkParser {
    fun parse(rawUri: String?): ScytaleDeepLink? {
        val trimmed = rawUri?.trim() ?: return null
        return when {
            trimmed.startsWith("scytale://", ignoreCase = true) ->
                ScytaleDeepLink.ContactPairing(trimmed)
            trimmed.startsWith("scytale-net://", ignoreCase = true) ->
                ScytaleDeepLink.NetworkProfileImport(trimmed)
            else -> null
        }
    }
}

class MainActivity : ComponentActivity() {

    private val pendingDeepLink = MutableStateFlow<ScytaleDeepLink?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Permissions are re-checked dynamically before camera/mic usage */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestCorePermissionsIfNeeded()
        handleIntent(intent)

        val repo = (application as ScytaleApp).repository

        setContent {
            val themeConfig by repo.themeStore.config.collectAsState()
            val wallpaperVersion by repo.themeStore.wallpaperVersion.collectAsState()
            var wallpaperBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

            val isLight = themeConfig.surfaceMode == SurfaceMode.LIGHT
            LaunchedEffect(isLight) {
                enableEdgeToEdge(
                    statusBarStyle = if (isLight) {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (isLight) {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    }
                )
            }

            LaunchedEffect(themeConfig.customWallpaperPath, wallpaperVersion) {
                wallpaperBitmap = withContext(Dispatchers.IO) {
                    repo.themeStore.loadWallpaperBitmap(themeConfig.customWallpaperPath)?.asImageBitmap()
                }
            }

            ScytaleTheme(config = themeConfig) {
                ScytaleBackdropBox(
                    config = themeConfig,
                    wallpaperBitmap = wallpaperBitmap,
                ) {
                    ScytaleRootHost(
                        repo = repo,
                        pendingDeepLinkFlow = pendingDeepLink,
                        onConsumeDeepLink = { pendingDeepLink.value = null }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as ScytaleApp).repository.setAppInForeground(true)
    }

    override fun onStop() {
        (application as ScytaleApp).repository.setAppInForeground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val repo = (application as ScytaleApp).repository
        val active = repo.activeCall.value
        if (active != null && active.withVideo && active.phase == FfiCallPhase.ACTIVE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(9, 16))
                    .build()
                runCatching { enterPictureInPictureMode(params) }
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        val chatPeerId = intent?.getStringExtra(ScytaleMessageNotifier.EXTRA_OPEN_CHAT_PEER_ID)
            ?.takeIf { it.isNotBlank() }
        if (chatPeerId != null) {
            pendingDeepLink.value = ScytaleDeepLink.OpenChat(chatPeerId)
            return
        }
        val data = intent?.dataString ?: return
        ScytaleDeepLinkParser.parse(data)?.let { pendingDeepLink.value = it }
    }

    private fun requestCorePermissionsIfNeeded() {
        val needed = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}

@Composable
private fun ScytaleRootHost(
    repo: ScytaleRepository,
    pendingDeepLinkFlow: MutableStateFlow<ScytaleDeepLink?>,
    onConsumeDeepLink: () -> Unit,
) {
    val initialized by repo.initialized.collectAsState()
    val initError by repo.initError.collectAsState()
    val onboardingComplete by repo.onboardingComplete.collectAsState()
    val alwaysReachable by repo.alwaysReachable.collectAsState()
    val localIdentity by repo.localIdentity.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val callHistory by repo.callHistory.collectAsState()
    val networkProfiles by repo.networkProfiles.collectAsState()
    val activeProfile by repo.activeProfile.collectAsState()
    val activeCall by repo.activeCall.collectAsState()
    val identityAlert by repo.identityAlert.collectAsState()
    val metrics by repo.metrics.collectAsState()
    val statusBanner by repo.statusBanner.collectAsState()
    val currentEndpoint by repo.telecomManager.currentEndpoint.collectAsState()
    val availableEndpoints by repo.telecomManager.availableEndpoints.collectAsState()
    val deepLink by pendingDeepLinkFlow.collectAsState()
    val themeConfig by repo.themeStore.config.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(statusBanner) {
        val msg = statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        repo.clearBanner()
    }

    if (!initialized) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (initError != null) {
                    Text(
                        "Vault Initialization Error",
                        style = MaterialTheme.typography.headlineSmall,
                        color = ScytaleCrimson
                    )
                    Text(initError!!, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Text(
                        "Unlocking hardware-backed SQLCipher vault…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        return
    }

    if (!onboardingComplete) {
        OnboardingScreen(
            localIdentity = localIdentity,
            strongBoxSupported = repo.keystoreVault.isStrongBoxSupported(),
            onComplete = { name, reachable -> repo.completeOnboarding(name, reachable) }
        )
        return
    }

    val navController = rememberNavController()

    // Route incoming scytale://, scytale-net://, or chat notification taps automatically
    LaunchedEffect(deepLink, contacts) {
        when (val link = deepLink) {
            is ScytaleDeepLink.ContactPairing -> navController.navigate("pairing")
            is ScytaleDeepLink.NetworkProfileImport -> navController.navigate("network")
            is ScytaleDeepLink.OpenChat -> {
                if (contacts.any { it.peerId == link.peerId }) {
                    navController.navigate("chat/${link.peerId}") {
                        launchSingleTop = true
                    }
                    onConsumeDeepLink()
                }
            }
            null -> Unit
        }
    }

    val remoteVideoSize by repo.remoteVideoSize.collectAsState()
    val remoteFrameReceived by repo.remoteFrameReceived.collectAsState()
    val videoSettings by repo.videoSettings.collectAsState()
    val chatSummaries by repo.chatSummaries.collectAsState()
    val chatMessagesByPeer by repo.chatMessagesByPeer.collectAsState()
    val logConfig by repo.logStore.config.collectAsState()
    val logEntries by repo.logStore.entries.collectAsState()
    val logDiskSizeBytes by repo.logStore.diskSizeBytes.collectAsState()
    val liveCall = activeCall

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(navController = navController, startDestination = "contacts") {
            composable("contacts") {
                ContactsScreen(
                    contacts = contacts,
                    chatSummaries = chatSummaries,
                    callHistory = callHistory,
                    activeProfile = activeProfile,
                    identityAlert = identityAlert,
                    onOpenChat = { contact -> navController.navigate("chat/${contact.peerId}") },
                    onVoiceCall = { repo.startOutgoingCall(it, withVideo = false) },
                    onVideoCall = { repo.startOutgoingCall(it, withVideo = true) },
                    onOpenSafetyNumber = { peerId -> navController.navigate("safety/$peerId") },
                    onOpenPairing = { navController.navigate("pairing") },
                    onOpenNetworkConnections = { navController.navigate("network") },
                    onOpenSettings = { navController.navigate("settings") },
                    onOpenLoopbackTest = { navController.navigate("loopback") },
                    onDismissIdentityAlert = { repo.dismissIdentityAlert() }
                )
            }

            composable(
                route = "chat/{peerId}",
                arguments = listOf(navArgument("peerId") { type = NavType.StringType })
            ) { entry ->
                val peerId = entry.arguments?.getString("peerId").orEmpty()
                DisposableEffect(peerId) {
                    repo.setActiveChatPeer(peerId)
                    onDispose { repo.setActiveChatPeer(null) }
                }
                val contact = contacts.firstOrNull { it.peerId == peerId }
                if (contact != null) {
                    ChatScreen(
                        contact = contact,
                        messages = chatMessagesByPeer[peerId].orEmpty(),
                        onLoadMessages = { repo.loadChatMessages(peerId) },
                        onMarkRead = { repo.markChatRead(peerId) },
                        onSendMessage = { text -> repo.sendChatMessage(peerId, text) },
                        onSendAttachment = { caption, fileName, mimeType, bytes ->
                            repo.sendChatAttachment(peerId, caption, fileName, mimeType, bytes)
                        },
                        onLoadAttachment = { msgId -> repo.loadChatAttachment(msgId) },
                        onExportAttachment = { msgId -> repo.exportAttachmentToShareUri(msgId) },
                        onRetryMessage = { msgId -> repo.retryChatMessage(peerId, msgId) },
                        onVoiceCall = { repo.startOutgoingCall(contact, withVideo = false) },
                        onVideoCall = { repo.startOutgoingCall(contact, withVideo = true) },
                        onOpenSafetyNumber = { navController.navigate("safety/$peerId") },
                        onBack = { navController.popBackStack() }
                    )
                }
            }

            composable("pairing") {
                val initialUri = (deepLink as? ScytaleDeepLink.ContactPairing)?.uri
                PairingScreen(
                    localIdentity = localIdentity,
                    initialImportUri = initialUri,
                    onExportCard = { compact -> repo.exportContactCard(compact) },
                    onImportCard = { uri, alias ->
                        onConsumeDeepLink()
                        repo.importContactCard(uri, alias)
                    },
                    onPairedSuccess = {
                        onConsumeDeepLink()
                        navController.popBackStack()
                    },
                    onBack = {
                        onConsumeDeepLink()
                        navController.popBackStack()
                    }
                )
            }

            composable(
                route = "safety/{peerId}",
                arguments = listOf(navArgument("peerId") { type = NavType.StringType })
            ) { entry ->
                val peerId = entry.arguments?.getString("peerId").orEmpty()
                val alias = contacts.firstOrNull { it.peerId == peerId }?.alias ?: peerId.take(12)
                SafetyNumberScreen(
                    peerId = peerId,
                    peerAlias = alias,
                    onLoadSafetyNumber = { repo.getSafetyNumber(it) },
                    onVerifyQr = { id, bytes -> repo.verifySafetyNumberQr(id, bytes) },
                    onMarkVerified = { id, verified -> repo.markContactVerified(id, verified) },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("network") {
                val initialProfileUri = (deepLink as? ScytaleDeepLink.NetworkProfileImport)?.uri
                val relayStatuses by repo.relayStatuses.collectAsState()
                NetworkConnectionsScreen(
                    profiles = networkProfiles,
                    activeProfile = activeProfile,
                    relayStatuses = relayStatuses,
                    initialImportUri = initialProfileUri,
                    onRefreshRelayStatuses = { repo.refreshRelayStatuses() },
                    onSaveAndApply = { profile, active ->
                        onConsumeDeepLink()
                        repo.saveAndApplyNetworkProfile(profile, active)
                    },
                    onActivateProfile = { repo.activateNetworkProfile(it) },
                    onDeleteProfile = { repo.deleteNetworkProfile(it) },
                    onImportProfile = {
                        onConsumeDeepLink()
                        repo.importNetworkProfile(it)
                    },
                    onExportProfileUri = { id, includeSecrets ->
                        repo.exportNetworkProfileUri(id, includeSecrets)
                    },
                    onProbeEndpoint = { url, kind, authMode, authSecret, headers ->
                        repo.probeEndpointWithOptions(url, kind, authMode, authSecret, headers)
                    },
                    onBack = {
                        onConsumeDeepLink()
                        navController.popBackStack()
                    }
                )
            }

            composable("appearance") {
                AppearanceScreen(
                    config = themeConfig,
                    onUpdateConfig = { transform -> repo.themeStore.update(transform) },
                    onPickCustomWallpaper = { uri -> repo.saveCustomWallpaper(uri) },
                    onClearCustomWallpaper = { repo.themeStore.clearCustomWallpaper() },
                    onResetDefaults = { repo.themeStore.resetDefaults() },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("settings") {
                SettingsScreen(
                    localIdentity = localIdentity,
                    activeProfile = activeProfile,
                    themeConfig = themeConfig,
                    alwaysReachable = alwaysReachable,
                    strongBoxSupported = repo.keystoreVault.isStrongBoxSupported(),
                    rustVersion = remember { runCatching { scytaleVersion() }.getOrDefault("1.0.0") },
                    logConfig = logConfig,
                    logDiskSizeBytes = logDiskSizeBytes,
                    onUpdateDisplayName = { repo.updateDisplayName(it) },
                    onToggleAlwaysReachable = { repo.setAlwaysReachable(it) },
                    onOpenAppearance = { navController.navigate("appearance") },
                    onOpenNetworkConnections = { navController.navigate("network") },
                    onOpenDeveloperLogs = { navController.navigate("devlogs") },
                    onOpenLoopbackDiagnostic = { navController.navigate("loopback") },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("devlogs") {
                DeveloperLogsScreen(
                    config = logConfig,
                    liveEntries = logEntries,
                    diskSizeBytes = logDiskSizeBytes,
                    onUpdateConfig = { enabled, level, maxBytes ->
                        repo.updateLogConfig(enabled, level, maxBytes)
                    },
                    onQueryPersisted = { query, level, source ->
                        repo.logStore.queryAllPersisted(query, level, source)
                    },
                    onFormatExport = { list -> repo.logStore.formatEntriesAsText(list) },
                    onClearLogs = { repo.logStore.clearLogs() },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("loopback") {
                LoopbackDiagnosticScreen(
                    cameraAnalysisExecutor = repo.cameraAnalysisExecutor,
                    onBack = { navController.popBackStack() }
                )
            }
        }

        // Full-screen Active Call overlay mounted cleanly above NavHost (zero NavHost teardown on hangup)
        if (liveCall != null && liveCall.phase != FfiCallPhase.IDLE) {
            ActiveCallScreen(
                callState = liveCall,
                metrics = metrics,
                remoteVideoSize = remoteVideoSize,
                remoteFrameReceived = remoteFrameReceived,
                videoSettings = videoSettings,
                onUpdateVideoSettings = { next, hwExp -> repo.updateVideoSettings(next, hwExp) },
                videoDiagnostics = { repo.videoDiagnostics() },
                cameraAnalysisExecutor = repo.cameraAnalysisExecutor,
                currentEndpoint = currentEndpoint,
                availableEndpoints = availableEndpoints,
                onToggleMute = { repo.setAudioMuted(it) },
                onToggleVideo = { repo.setVideoEnabled(it) },
                onSelectEndpoint = { repo.telecomManager.requestAudioEndpoint(it) },
                onRotateSframeKeys = { repo.rotateMediaKeysNow() },
                onOpenSafetyNumber = { peerId ->
                    repo.hangupImmediate(liveCall.callId)
                    navController.navigate("safety/$peerId")
                },
                onAttachRemoteSurface = { repo.attachRemoteVideoSurface(it) },
                onDetachRemoteSurface = { repo.detachRemoteVideoSurface() },
                onCameraFrame = { repo.submitCameraFrame(it) },
                onHangupImmediate = { repo.hangupImmediate(liveCall.callId) }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(16.dp)
        )
    }
}
