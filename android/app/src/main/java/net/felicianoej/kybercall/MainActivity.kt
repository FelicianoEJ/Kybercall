package net.felicianoej.kybercall

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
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
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import net.felicianoej.kybercall.bridge.KybercallRepository
import net.felicianoej.kybercall.telecom.KybercallMessageNotifier
import net.felicianoej.kybercall.ui.call.ActiveCallScreen
import net.felicianoej.kybercall.ui.call.LoopbackDiagnosticScreen
import net.felicianoej.kybercall.ui.chat.ChatScreen
import net.felicianoej.kybercall.ui.chat.GroupChatScreen
import net.felicianoej.kybercall.ui.contacts.ContactsScreen
import net.felicianoej.kybercall.ui.network.NetworkConnectionsScreen
import net.felicianoej.kybercall.ui.onboarding.OnboardingScreen
import net.felicianoej.kybercall.ui.pairing.PairingScreen
import net.felicianoej.kybercall.ui.safety.SafetyNumberScreen
import net.felicianoej.kybercall.ui.security.BiometricLockOverlay
import net.felicianoej.kybercall.ui.security.SecuritySettingsScreen
import net.felicianoej.kybercall.ui.settings.AppearanceScreen
import net.felicianoej.kybercall.ui.settings.DeveloperLogsScreen
import net.felicianoej.kybercall.ui.settings.GuidesScreen
import net.felicianoej.kybercall.ui.settings.SettingsScreen
import net.felicianoej.kybercall.ui.theme.KybercallBackdropBox
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallTheme
import net.felicianoej.kybercall.ui.theme.SurfaceMode
import uniffi.kybercall_ffi.FfiCallPhase
import uniffi.kybercall_ffi.kybercallVersion

/**
 * Deep-link target parsed from `kybercall://pair?...`, `kybercall-net://profile?...`,
 * or incoming encrypted 1:1 / group chat notification taps.
 */
sealed class KybercallDeepLink {
    data class ContactPairing(val uri: String) : KybercallDeepLink()
    data class NetworkProfileImport(val uri: String) : KybercallDeepLink()
    data class OpenChat(val peerId: String) : KybercallDeepLink()
    data class OpenGroupChat(val groupId: String) : KybercallDeepLink()
}

object KybercallDeepLinkParser {
    fun parse(rawUri: String?): KybercallDeepLink? {
        val trimmed = rawUri?.trim() ?: return null
        return when {
            trimmed.startsWith("kybercall://", ignoreCase = true) ->
                KybercallDeepLink.ContactPairing(trimmed)
            trimmed.startsWith("kybercall-net://", ignoreCase = true) ->
                KybercallDeepLink.NetworkProfileImport(trimmed)
            else -> null
        }
    }
}

/**
 * Pure-Kotlin window wake & lockscreen policy for active E2EE calls (JVM unit-tested).
 */
object CallWindowPolicy {
    fun shouldKeepScreenOn(
        phase: FfiCallPhase?,
        withVideo: Boolean,
        localVideoEnabled: Boolean,
        remoteVideoEnabled: Boolean,
    ): Boolean {
        if (phase == null || phase == FfiCallPhase.IDLE || phase == FfiCallPhase.ENDING) {
            return false
        }
        return withVideo || localVideoEnabled || remoteVideoEnabled
    }

    fun shouldShowOverLockScreen(phase: FfiCallPhase?): Boolean {
        return phase != null && phase != FfiCallPhase.IDLE && phase != FfiCallPhase.ENDING
    }
}

class MainActivity : FragmentActivity() {

    private val pendingDeepLink = MutableStateFlow<KybercallDeepLink?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Permissions are re-checked dynamically before camera/mic usage */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestCorePermissionsIfNeeded()
        handleIntent(intent)

        val repo = (application as KybercallApp).repository
        // Synchronously configure keep-screen-on & lockscreen handoff flags BEFORE the first frame
        // so answering a call from IncomingCallActivity / CallStyle notification over a locked screen
        // never briefly dims or gets pushed behind keyguard.
        applyCallWindowFlags(repo.activeCall.value)

        setContent {
            val themeConfig by repo.themeStore.config.collectAsState()
            val securityConfig by repo.securityStore.config.collectAsState()
            val isAppLocked by repo.isAppLocked.collectAsState()
            val activeCall by repo.activeCall.collectAsState()
            val wallpaperVersion by repo.themeStore.wallpaperVersion.collectAsState()
            var wallpaperBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

            // Enforce FLAG_SECURE whenever screenshot protection or biometric vault lock is active
            val shouldBlockCapture = securityConfig.blockScreenshots || isAppLocked
            LaunchedEffect(shouldBlockCapture) {
                if (shouldBlockCapture) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            // Reactively maintain FLAG_KEEP_SCREEN_ON & lockscreen visibility across call transitions
            val keepScreenOn = CallWindowPolicy.shouldKeepScreenOn(
                phase = activeCall?.phase,
                withVideo = activeCall?.withVideo == true,
                localVideoEnabled = activeCall?.videoEnabled == true,
                remoteVideoEnabled = activeCall?.remoteVideoEnabled == true,
            )
            val showOverLockScreen = CallWindowPolicy.shouldShowOverLockScreen(activeCall?.phase)
            LaunchedEffect(keepScreenOn, showOverLockScreen) {
                applyCallWindowFlags(
                    keepScreenOn = keepScreenOn,
                    showOverLockScreen = showOverLockScreen,
                )
            }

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

            KybercallTheme(config = themeConfig) {
                KybercallBackdropBox(
                    config = themeConfig,
                    wallpaperBitmap = wallpaperBitmap,
                ) {
                    KybercallRootHost(
                        repo = repo,
                        pendingDeepLinkFlow = pendingDeepLink,
                        onConsumeDeepLink = { pendingDeepLink.value = null }
                    )
                }
            }
        }
    }

    private fun applyCallWindowFlags(call: uniffi.kybercall_ffi.FfiCallStateEvent?) {
        applyCallWindowFlags(
            keepScreenOn = CallWindowPolicy.shouldKeepScreenOn(
                phase = call?.phase,
                withVideo = call?.withVideo == true,
                localVideoEnabled = call?.videoEnabled == true,
                remoteVideoEnabled = call?.remoteVideoEnabled == true,
            ),
            showOverLockScreen = CallWindowPolicy.shouldShowOverLockScreen(call?.phase),
        )
    }

    private fun applyCallWindowFlags(keepScreenOn: Boolean, showOverLockScreen: Boolean) {
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(showOverLockScreen)
            setTurnScreenOn(showOverLockScreen)
        } else {
            @Suppress("DEPRECATION")
            if (showOverLockScreen) {
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            } else {
                window.clearFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as KybercallApp).repository.setAppInForeground(true)
    }

    override fun onStop() {
        (application as KybercallApp).repository.setAppInForeground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        val repo = (application as KybercallApp).repository
        applyCallWindowFlags(repo.activeCall.value)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val repo = (application as KybercallApp).repository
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
        val groupId = intent?.getStringExtra(KybercallMessageNotifier.EXTRA_OPEN_GROUP_ID)
            ?.takeIf { it.isNotBlank() }
        if (groupId != null) {
            pendingDeepLink.value = KybercallDeepLink.OpenGroupChat(groupId)
            return
        }
        val chatPeerId = intent?.getStringExtra(KybercallMessageNotifier.EXTRA_OPEN_CHAT_PEER_ID)
            ?.takeIf { it.isNotBlank() }
        if (chatPeerId != null) {
            pendingDeepLink.value = KybercallDeepLink.OpenChat(chatPeerId)
            return
        }
        val data = intent?.dataString ?: return
        KybercallDeepLinkParser.parse(data)?.let { pendingDeepLink.value = it }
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
private fun KybercallRootHost(
    repo: KybercallRepository,
    pendingDeepLinkFlow: MutableStateFlow<KybercallDeepLink?>,
    onConsumeDeepLink: () -> Unit,
) {
    val initialized by repo.initialized.collectAsState()
    val initError by repo.initError.collectAsState()
    val onboardingComplete by repo.onboardingComplete.collectAsState()
    val isAppLocked by repo.isAppLocked.collectAsState()
    val isWiping by repo.isWiping.collectAsState()
    val securityConfig by repo.securityStore.config.collectAsState()
    val alwaysReachable by repo.alwaysReachable.collectAsState()
    val localIdentity by repo.localIdentity.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val groups by repo.groups.collectAsState()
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
                        color = KybercallCrimson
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
        Box(modifier = Modifier.fillMaxSize()) {
            OnboardingScreen(
                localIdentity = localIdentity,
                strongBoxSupported = repo.keystoreVault.isStrongBoxSupported(),
                onComplete = { name, reachable -> repo.completeOnboarding(name, reachable) }
            )
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(16.dp)
            )
        }
        return
    }

    val navController = rememberNavController()

    // Route incoming kybercall://, kybercall-net://, or 1:1 / group chat notification taps automatically
    LaunchedEffect(deepLink, contacts, groups) {
        when (val link = deepLink) {
            is KybercallDeepLink.ContactPairing -> navController.navigate("pairing")
            is KybercallDeepLink.NetworkProfileImport -> navController.navigate("network")
            is KybercallDeepLink.OpenChat -> {
                if (contacts.any { it.peerId == link.peerId }) {
                    navController.navigate("chat/${link.peerId}") {
                        launchSingleTop = true
                    }
                    onConsumeDeepLink()
                }
            }
            is KybercallDeepLink.OpenGroupChat -> {
                if (groups.any { it.groupId == link.groupId }) {
                    navController.navigate("group/${link.groupId}") {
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
    val groupMessagesById by repo.groupMessagesById.collectAsState()
    val mediaConfig by repo.mediaStore.config.collectAsState()
    val fileTransferProgress by repo.fileTransferProgress.collectAsState()
    val logConfig by repo.logStore.config.collectAsState()
    val logEntries by repo.logStore.entries.collectAsState()
    val logDiskSizeBytes by repo.logStore.diskSizeBytes.collectAsState()
    val liveCall = activeCall

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(navController = navController, startDestination = "contacts") {
            composable("contacts") {
                ContactsScreen(
                    contacts = contacts,
                    groups = groups,
                    chatSummaries = chatSummaries,
                    callHistory = callHistory,
                    activeProfile = activeProfile,
                    identityAlert = identityAlert,
                    onOpenChat = { contact -> navController.navigate("chat/${contact.peerId}") },
                    onOpenGroup = { group -> navController.navigate("group/${group.groupId}") },
                    onCreateGroup = { name, memberPeerIds ->
                        repo.createGroup(name, memberPeerIds) { created ->
                            navController.navigate("group/${created.groupId}")
                        }
                    },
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
                        mediaConfig = mediaConfig,
                        fileTransferProgress = fileTransferProgress,
                        voicePlayer = repo.voicePlayer,
                        onLoadMessages = { repo.loadChatMessages(peerId) },
                        onMarkRead = { repo.markChatRead(peerId) },
                        onSendMessage = { text -> repo.sendChatMessage(peerId, text) },
                        onSendAttachment = { caption, fileName, mimeType, bytes, voiceDurMs ->
                            repo.sendChatAttachment(peerId, caption, fileName, mimeType, bytes, voiceDurMs)
                        },
                        onSendFileFromPath = { caption, fileName, mimeType, stagedPath, previewJpeg ->
                            repo.sendChatFileFromPath(peerId, caption, fileName, mimeType, stagedPath, previewJpeg)
                        },
                        onDownloadFileTransfer = { transferId -> repo.downloadFileTransfer(transferId) },
                        onLoadAttachment = { msgId -> repo.loadChatAttachment(msgId) },
                        onExportAttachment = { msgId -> repo.exportAttachmentToShareUri(msgId) },
                        onSaveAttachmentToDevice = { msgId -> repo.saveAttachmentToDevice(msgId, isGroup = false) },
                        onRetryMessage = { msgId -> repo.retryChatMessage(peerId, msgId) },
                        onVoiceCall = { repo.startOutgoingCall(contact, withVideo = false) },
                        onVideoCall = { repo.startOutgoingCall(contact, withVideo = true) },
                        onOpenSafetyNumber = { navController.navigate("safety/$peerId") },
                        onBack = { navController.popBackStack() }
                    )
                }
            }

            composable(
                route = "group/{groupId}",
                arguments = listOf(navArgument("groupId") { type = NavType.StringType })
            ) { entry ->
                val groupId = entry.arguments?.getString("groupId").orEmpty()
                DisposableEffect(groupId) {
                    repo.setActiveGroup(groupId)
                    onDispose { repo.setActiveGroup(null) }
                }
                val group = groups.firstOrNull { it.groupId == groupId }
                if (group != null) {
                    GroupChatScreen(
                        group = group,
                        contacts = contacts,
                        messages = groupMessagesById[groupId].orEmpty(),
                        mediaConfig = mediaConfig,
                        fileTransferProgress = fileTransferProgress,
                        voicePlayer = repo.voicePlayer,
                        onLoadMessages = { repo.loadGroupMessages(groupId) },
                        onMarkRead = { repo.markGroupRead(groupId) },
                        onSendMessage = { text -> repo.sendGroupMessage(groupId, text) },
                        onSendAttachment = { caption, fileName, mimeType, bytes, voiceDurMs ->
                            repo.sendGroupAttachment(groupId, caption, fileName, mimeType, bytes, voiceDurMs)
                        },
                        onSendFileFromPath = { caption, fileName, mimeType, stagedPath, previewJpeg ->
                            repo.sendGroupFileFromPath(groupId, caption, fileName, mimeType, stagedPath, previewJpeg)
                        },
                        onDownloadFileTransfer = { transferId -> repo.downloadFileTransfer(transferId) },
                        onLoadAttachment = { msgId -> repo.loadGroupAttachment(msgId) },
                        onExportAttachment = { msgId -> repo.exportGroupAttachmentToShareUri(msgId) },
                        onSaveAttachmentToDevice = { msgId -> repo.saveAttachmentToDevice(msgId, isGroup = true) },
                        onRetryMessage = { msgId -> repo.retryGroupMessage(groupId, msgId) },
                        onRenameGroup = { newName -> repo.renameGroup(groupId, newName) },
                        onAddMember = { peerId -> repo.addGroupMember(groupId, peerId) },
                        onLeaveGroup = {
                            repo.leaveGroup(groupId) {
                                navController.popBackStack()
                            }
                        },
                        onBack = { navController.popBackStack() }
                    )
                }
            }

            composable("pairing") {
                val initialUri = (deepLink as? KybercallDeepLink.ContactPairing)?.uri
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
                val initialProfileUri = (deepLink as? KybercallDeepLink.NetworkProfileImport)?.uri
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

            composable("security") {
                SecuritySettingsScreen(
                    config = securityConfig,
                    strongBoxSupported = repo.keystoreVault.isStrongBoxSupported(),
                    isWiping = isWiping,
                    onUpdateConfig = { transform -> repo.securityStore.update(transform) },
                    onLockNow = { repo.lockNow() },
                    onExecuteSelfDestruct = { repo.executeSelfDestructWipe("manual") },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("storage_media") {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                net.felicianoej.kybercall.ui.settings.StorageMediaSettingsScreen(
                    config = mediaConfig,
                    onMeasureStorage = { repo.mediaStore.measureStorageUsage(ctx) },
                    onUpdateConfig = { transform -> repo.updateMediaConfig(transform) },
                    onShredExportCacheNow = { repo.shredExportCacheNow() },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("guides") {
                GuidesScreen(
                    onOpenNetworkConnections = { navController.navigate("network") },
                    onOpenSecuritySettings = { navController.navigate("security") },
                    onOpenStorageMedia = { navController.navigate("storage_media") },
                    onOpenAppearance = { navController.navigate("appearance") },
                    onOpenDeveloperLogs = { navController.navigate("devlogs") },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("settings") {
                SettingsScreen(
                    localIdentity = localIdentity,
                    activeProfile = activeProfile,
                    themeConfig = themeConfig,
                    securityConfig = securityConfig,
                    mediaConfig = mediaConfig,
                    alwaysReachable = alwaysReachable,
                    strongBoxSupported = repo.keystoreVault.isStrongBoxSupported(),
                    rustVersion = remember { runCatching { kybercallVersion() }.getOrDefault("1.0.0") },
                    logConfig = logConfig,
                    logDiskSizeBytes = logDiskSizeBytes,
                    onUpdateDisplayName = { repo.updateDisplayName(it) },
                    onToggleAlwaysReachable = { repo.setAlwaysReachable(it) },
                    onOpenSecuritySettings = { navController.navigate("security") },
                    onOpenStorageMedia = { navController.navigate("storage_media") },
                    onOpenGuides = { navController.navigate("guides") },
                    onOpenAppearance = { navController.navigate("appearance") },
                    onOpenNetworkConnections = { navController.navigate("network") },
                    onOpenDeveloperLogs = { navController.navigate("devlogs") },
                    onOpenLoopbackDiagnostic = { navController.navigate("loopback") },
                    onOpenLegal = { doc -> navController.navigate("legal/${doc.routeKey}") },
                    onBack = { navController.popBackStack() }
                )
            }

            composable(
                route = "legal/{tab}",
                arguments = listOf(navArgument("tab") { type = NavType.StringType })
            ) { entry ->
                val initialDoc = net.felicianoej.kybercall.ui.settings.LegalDocumentType.fromRouteKey(
                    entry.arguments?.getString("tab")
                )
                net.felicianoej.kybercall.ui.settings.LegalDocumentsScreen(
                    initialDocument = initialDoc,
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
        } else if (isAppLocked) {
            BiometricLockOverlay(
                securityConfig = securityConfig,
                onUnlocked = { repo.unlockApp() },
                onFailedAttempt = { repo.recordFailedUnlock() }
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
