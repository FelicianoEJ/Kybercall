package org.scytale.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.MutableStateFlow
import org.scytale.app.bridge.ScytaleRepository
import org.scytale.app.ui.call.ActiveCallScreen
import org.scytale.app.ui.call.LoopbackDiagnosticScreen
import org.scytale.app.ui.contacts.ContactsScreen
import org.scytale.app.ui.network.NetworkConnectionsScreen
import org.scytale.app.ui.onboarding.OnboardingScreen
import org.scytale.app.ui.pairing.PairingScreen
import org.scytale.app.ui.safety.SafetyNumberScreen
import org.scytale.app.ui.settings.SettingsScreen
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleEmerald
import org.scytale.app.ui.theme.ScytaleTheme
import uniffi.scytale_ffi.FfiCallPhase
import uniffi.scytale_ffi.scytaleVersion

/**
 * Deep-link target parsed from `scytale://pair?...` or `scytale-net://profile?...` Intents.
 */
sealed class ScytaleDeepLink {
    data class ContactPairing(val uri: String) : ScytaleDeepLink()
    data class NetworkProfileImport(val uri: String) : ScytaleDeepLink()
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
        super.onCreate(savedInstanceState)
        requestCorePermissionsIfNeeded()
        handleIntent(intent)

        val repo = (application as ScytaleApp).repository

        setContent {
            ScytaleTheme {
                ScytaleRootHost(
                    repo = repo,
                    pendingDeepLinkFlow = pendingDeepLink,
                    onConsumeDeepLink = { pendingDeepLink.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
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
                .background(MaterialTheme.colorScheme.background)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (initError != null) {
                    Text("Vault Initialization Error", style = MaterialTheme.typography.headlineSmall, color = ScytaleCrimson)
                    Text(initError!!, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    CircularProgressIndicator(color = ScytaleEmerald)
                    Text("Unlocking hardware-backed SQLCipher vault…", color = MaterialTheme.colorScheme.onSurfaceVariant)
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

    // Route incoming scytale:// or scytale-net:// deep links automatically
    LaunchedEffect(deepLink) {
        when (deepLink) {
            is ScytaleDeepLink.ContactPairing -> navController.navigate("pairing")
            is ScytaleDeepLink.NetworkProfileImport -> navController.navigate("network")
            null -> Unit
        }
    }

    // Active Call takes full-screen priority whenever a call is live (unless inspecting Safety Number)
    val liveCall = activeCall
    if (liveCall != null && liveCall.phase != FfiCallPhase.IDLE) {
        ActiveCallScreen(
            callState = liveCall,
            metrics = metrics,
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
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(navController = navController, startDestination = "contacts") {
            composable("contacts") {
                ContactsScreen(
                    contacts = contacts,
                    callHistory = callHistory,
                    activeProfile = activeProfile,
                    identityAlert = identityAlert,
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

            composable("pairing") {
                val initialUri = (deepLink as? ScytaleDeepLink.ContactPairing)?.uri
                PairingScreen(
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
                NetworkConnectionsScreen(
                    profiles = networkProfiles,
                    activeProfile = activeProfile,
                    initialImportUri = initialProfileUri,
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
                    onExportProfileUri = { repo.exportNetworkProfileUri(it) },
                    onProbeEndpoint = { url, kind -> repo.probeEndpoint(url, kind) },
                    onBack = {
                        onConsumeDeepLink()
                        navController.popBackStack()
                    }
                )
            }

            composable("settings") {
                SettingsScreen(
                    localIdentity = localIdentity,
                    activeProfile = activeProfile,
                    alwaysReachable = alwaysReachable,
                    strongBoxSupported = repo.keystoreVault.isStrongBoxSupported(),
                    rustVersion = remember { runCatching { scytaleVersion() }.getOrDefault("0.1.0") },
                    onUpdateDisplayName = { repo.updateDisplayName(it) },
                    onToggleAlwaysReachable = { repo.setAlwaysReachable(it) },
                    onOpenNetworkConnections = { navController.navigate("network") },
                    onOpenLoopbackDiagnostic = { navController.navigate("loopback") },
                    onBack = { navController.popBackStack() }
                )
            }

            composable("loopback") {
                LoopbackDiagnosticScreen(onBack = { navController.popBackStack() })
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
        )
    }
}
