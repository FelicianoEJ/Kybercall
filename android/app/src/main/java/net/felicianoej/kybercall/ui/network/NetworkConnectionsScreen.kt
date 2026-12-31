package net.felicianoej.kybercall.ui.network

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.felicianoej.kybercall.ui.components.CameraQrScanner
import net.felicianoej.kybercall.ui.components.QrCodeUtils
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.kybercallGlass
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors
import uniffi.kybercall_ffi.FfiDiscoveryConfig
import uniffi.kybercall_ffi.FfiEndpointProbeResult
import uniffi.kybercall_ffi.FfiHttpHeaderEntry
import uniffi.kybercall_ffi.FfiIrohRelayPolicy
import uniffi.kybercall_ffi.FfiNetworkProfile
import uniffi.kybercall_ffi.FfiNetworkProfileEntry
import uniffi.kybercall_ffi.FfiRelayAuthMode
import uniffi.kybercall_ffi.FfiRelayServer
import uniffi.kybercall_ffi.FfiRelayStatus
import uniffi.kybercall_ffi.FfiSignalingBackendKind
import uniffi.kybercall_ffi.FfiSignalingEndpoint
import uniffi.kybercall_ffi.defaultZeroServerProfile
import java.util.UUID

/**
 * Runtime-extensible Server & Connection Manager.
 *
 * Allows configuring zero or arbitrarily many custom Iroh QUIC relays (with optional Iroh Services
 * API key local token minting, Bearer tokens, and QAD port overrides), Nostr (`wss://`) or generic
 * WebSocket signaling relays (with optional custom HTTP request headers), custom Pkarr/DNS
 * discovery publishers, Force-Relay IP privacy, optional Tor/Orbot SOCKS5 proxies, live home-relay
 * auth/connection diagnostics, zero-restart hot-reloading, and secret-safe `kybercall-net://` sharing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkConnectionsScreen(
    profiles: List<FfiNetworkProfileEntry>,
    activeProfile: FfiNetworkProfile?,
    relayStatuses: List<FfiRelayStatus>,
    initialImportUri: String? = null,
    onRefreshRelayStatuses: () -> Unit,
    onSaveAndApply: suspend (FfiNetworkProfile, Boolean) -> Result<Unit>,
    onActivateProfile: suspend (String) -> Result<FfiNetworkProfile>,
    onDeleteProfile: suspend (String) -> Result<Unit>,
    onImportProfile: suspend (String) -> Result<FfiNetworkProfile>,
    onExportProfileUri: suspend (profileId: String, includeSecrets: Boolean) -> Result<String>,
    onProbeEndpoint: suspend (
        url: String,
        kind: FfiSignalingBackendKind?,
        authMode: FfiRelayAuthMode?,
        authSecret: String?,
        customHeaders: List<FfiHttpHeaderEntry>,
    ) -> FfiEndpointProbeResult,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    var editingProfile by remember(activeProfile?.id) {
        mutableStateOf(activeProfile ?: defaultZeroServerProfile())
    }
    var relayPolicyMode by remember(editingProfile.id) {
        mutableIntStateOf(
            when (editingProfile.irohRelayPolicy) {
                is FfiIrohRelayPolicy.Disabled -> 0
                is FfiIrohRelayPolicy.CustomOnly -> 1
                is FfiIrohRelayPolicy.DefaultPlusCustom -> 2
            }
        )
    }
    var customRelays by remember(editingProfile.id) {
        mutableStateOf(
            when (val p = editingProfile.irohRelayPolicy) {
                is FfiIrohRelayPolicy.Disabled -> emptyList()
                is FfiIrohRelayPolicy.CustomOnly -> p.relays
                is FfiIrohRelayPolicy.DefaultPlusCustom -> p.relays
            }
        )
    }
    var profileName by remember(editingProfile.id) { mutableStateOf(editingProfile.name) }
    var enableMdns by remember(editingProfile.id) { mutableStateOf(editingProfile.discovery.enableMdns) }
    var enablePublicDns by remember(editingProfile.id) { mutableStateOf(editingProfile.discovery.enablePublicDnsLookup) }
    var customPkarrUrl by remember(editingProfile.id) { mutableStateOf(editingProfile.discovery.customPkarrUrl.orEmpty()) }
    var signalingEndpoints by remember(editingProfile.id) { mutableStateOf(editingProfile.signalingEndpoints) }
    var forceRelayOnly by remember(editingProfile.id) { mutableStateOf(editingProfile.forceRelayOnly) }
    var socks5Proxy by remember(editingProfile.id) { mutableStateOf(editingProfile.socks5Proxy.orEmpty()) }

    val probeResults = remember { mutableStateMapOf<String, FfiEndpointProbeResult>() }
    var feedback by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    var editingRelayIndex by remember { mutableStateOf<Int?>(null) }
    var showRelayDialog by remember { mutableStateOf(false) }
    var editingSignalingIndex by remember { mutableStateOf<Int?>(null) }
    var showSignalingDialog by remember { mutableStateOf(false) }

    var showExportDialogProfileId by remember { mutableStateOf<String?>(null) }
    var exportIncludeSecrets by remember { mutableStateOf(false) }
    var exportDialogUri by remember { mutableStateOf<String?>(null) }
    var showImportDialog by remember { mutableStateOf(!initialImportUri.isNullOrBlank()) }

    // Poll live home relay statuses briefly while this screen is visible so auth errors appear live
    LaunchedEffect(Unit) {
        onRefreshRelayStatuses()
        repeat(4) {
            delay(2_000L)
            onRefreshRelayStatuses()
        }
    }

    fun loadIntoEditor(p: FfiNetworkProfile) {
        editingProfile = p
        profileName = p.name
        relayPolicyMode = when (p.irohRelayPolicy) {
            is FfiIrohRelayPolicy.Disabled -> 0
            is FfiIrohRelayPolicy.CustomOnly -> 1
            is FfiIrohRelayPolicy.DefaultPlusCustom -> 2
        }
        customRelays = when (val pol = p.irohRelayPolicy) {
            is FfiIrohRelayPolicy.Disabled -> emptyList()
            is FfiIrohRelayPolicy.CustomOnly -> pol.relays
            is FfiIrohRelayPolicy.DefaultPlusCustom -> pol.relays
        }
        enableMdns = p.discovery.enableMdns
        enablePublicDns = p.discovery.enablePublicDnsLookup
        customPkarrUrl = p.discovery.customPkarrUrl.orEmpty()
        signalingEndpoints = p.signalingEndpoints
        forceRelayOnly = p.forceRelayOnly
        socks5Proxy = p.socks5Proxy.orEmpty()
    }

    fun buildEditedProfile(): FfiNetworkProfile {
        val policy = when (relayPolicyMode) {
            1 -> FfiIrohRelayPolicy.CustomOnly(customRelays)
            2 -> FfiIrohRelayPolicy.DefaultPlusCustom(customRelays)
            else -> FfiIrohRelayPolicy.Disabled
        }
        return FfiNetworkProfile(
            id = editingProfile.id,
            name = profileName.trim().ifBlank { "Custom Profile" },
            irohRelayPolicy = policy,
            discovery = FfiDiscoveryConfig(
                enableMdns = enableMdns,
                customPkarrUrl = customPkarrUrl.trim().takeIf { it.isNotEmpty() },
                enablePublicDnsLookup = enablePublicDns,
            ),
            signalingEndpoints = signalingEndpoints,
            forceRelayOnly = forceRelayOnly,
            socks5Proxy = socks5Proxy.trim().takeIf { it.isNotEmpty() },
        )
    }

    LaunchedEffect(initialImportUri) {
        if (!initialImportUri.isNullOrBlank()) {
            showImportDialog = true
        }
    }

    LaunchedEffect(showExportDialogProfileId, exportIncludeSecrets) {
        val id = showExportDialogProfileId ?: return@LaunchedEffect
        onExportProfileUri(id, exportIncludeSecrets)
            .onSuccess { exportDialogUri = it }
            .onFailure {
                showExportDialogProfileId = null
                feedback = "Save this profile first before exporting."
                isError = true
            }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = { Text("Network Connections") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshRelayStatuses) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh Relay Status",
                            tint = cs.primary
                        )
                    }
                    IconButton(onClick = { showImportDialog = true }) {
                        Icon(
                            Icons.Default.QrCode2,
                            contentDescription = "Import Profile",
                            tint = cs.secondary
                        )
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 0. Live Home Relay Connection & Authentication Diagnostics
            if (relayStatuses.isNotEmpty() || relayPolicyMode != 0) {
                SectionCard(title = "Live Relay Status") {
                    if (relayStatuses.isEmpty()) {
                        Text(
                            text = if (relayPolicyMode == 0) {
                                "Relays disabled (Direct IP & LAN mDNS only)."
                            } else {
                                "No active home relay connected yet. Tap 'Save & Hot-Reload Now' below, then tap Refresh."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant
                        )
                    } else {
                        relayStatuses.forEach { st ->
                            val (dotColor, statusText) = when {
                                st.connected -> cs.primary to "Connected"
                                !st.authDeniedReason.isNullOrBlank() ->
                                    KybercallCrimson to "Auth Denied: ${st.authDeniedReason}"
                                st.protocolIncompatible ->
                                    KybercallCrimson to "Relay protocol incompatible"
                                !st.lastError.isNullOrBlank() ->
                                    KybercallAmber to "Error: ${st.lastError}"
                                else -> KybercallAmber to "Connecting…"
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .kybercallGlass(shape = RoundedCornerShape(12.dp), elevated = true)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = st.url,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = cs.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = dotColor
                                )
                                if (!st.authDeniedReason.isNullOrBlank()) {
                                    Text(
                                        text = "Tip: Tap the edit icon on your relay below and select 'Iroh API Key' (paste your services… key) or 'Bearer Token'.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 1. Profile Switcher Row
            Text(
                "NETWORK PROFILES (HOT-RELOADABLE)",
                style = MaterialTheme.typography.labelSmall,
                color = cs.secondary
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                profiles.forEach { entry ->
                    FilterChip(
                        selected = editingProfile.id == entry.profile.id,
                        onClick = {
                            loadIntoEditor(entry.profile)
                            if (!entry.isActive) {
                                scope.launch {
                                    onActivateProfile(entry.profile.id)
                                        .onSuccess {
                                            feedback = "Activated ${it.name} live (zero restart)"
                                            isError = false
                                        }
                                        .onFailure {
                                            feedback = it.message ?: "Failed to activate profile"
                                            isError = true
                                        }
                                }
                            }
                        },
                        label = {
                            Text(if (entry.isActive) "${entry.profile.name} (Active)" else entry.profile.name)
                        }
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = {
                        val fresh = FfiNetworkProfile(
                            id = "custom-${UUID.randomUUID().toString().take(8)}",
                            name = "Custom Server Profile",
                            irohRelayPolicy = FfiIrohRelayPolicy.CustomOnly(emptyList()),
                            discovery = FfiDiscoveryConfig(
                                enableMdns = true,
                                customPkarrUrl = null,
                                enablePublicDnsLookup = true
                            ),
                            signalingEndpoints = emptyList(),
                            forceRelayOnly = false,
                            socks5Proxy = null
                        )
                        loadIntoEditor(fresh)
                    },
                    label = { Text("+ New Profile") }
                )
            }

            OutlinedTextField(
                value = profileName,
                onValueChange = { profileName = it },
                label = { Text("Profile Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // 2. Iroh QUIC Relay Policy
            SectionCard(title = "Iroh QUIC Relays (NAT Traversal)") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = relayPolicyMode == 0,
                        onClick = {
                            relayPolicyMode = 0
                            forceRelayOnly = false
                        },
                        label = { Text("Zero Relays") }
                    )
                    FilterChip(
                        selected = relayPolicyMode == 1,
                        onClick = { relayPolicyMode = 1 },
                        label = { Text("Custom Only") }
                    )
                    FilterChip(
                        selected = relayPolicyMode == 2,
                        onClick = { relayPolicyMode = 2 },
                        label = { Text("Public + Custom") }
                    )
                }

                when (relayPolicyMode) {
                    0 -> Text(
                        text = "Direct IP and same-Wi-Fi LAN mDNS only. Zero external relay servers are contacted (use 'Public + Custom' for Iroh's free public relays, or 'Custom Only' for your own / n0 Shared relay).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                    1 -> Text(
                        text = "Connects strictly through the custom relay(s) below. For n0 Community/Shared relays, add your Iroh Services API Key (services…) via the relay editor.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                    else -> Text(
                        text = "Uses Iroh's free public n0.computer relays (no API key needed) plus any custom relays you add below. Enable Public Pkarr / DNS Lookup below for cross-network peer discovery.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                }

                if (relayPolicyMode != 0) {
                    customRelays.forEachIndexed { idx, relay ->
                        val authBadge = when (relay.authMode) {
                            FfiRelayAuthMode.NONE -> "No auth"
                            FfiRelayAuthMode.IROH_SERVICES_API_KEY ->
                                "Iroh API Key (${RelayConfigHelpers.maskSecretForDisplay(relay.authSecret)})"
                            FfiRelayAuthMode.BEARER_TOKEN ->
                                "Bearer (${RelayConfigHelpers.maskSecretForDisplay(relay.authSecret)})"
                        }
                        val qadBadge = when (val port = relay.quicPort) {
                            null -> "QAD: 7842"
                            0.toUShort() -> "HTTPS-only"
                            else -> "QAD: $port"
                        }
                        EndpointRow(
                            title = relay.name.ifBlank { "Iroh Relay" },
                            url = relay.url,
                            subtitle = "$authBadge · $qadBadge",
                            enabled = relay.enabled,
                            probe = probeResults[relay.url],
                            onToggle = { on ->
                                customRelays = customRelays.toMutableList().also {
                                    it[idx] = relay.copy(enabled = on)
                                }
                            },
                            onEdit = {
                                editingRelayIndex = idx
                                showRelayDialog = true
                            },
                            onProbe = {
                                scope.launch {
                                    probeResults[relay.url] = onProbeEndpoint(
                                        relay.url,
                                        null,
                                        relay.authMode,
                                        relay.authSecret,
                                        emptyList()
                                    )
                                }
                            },
                            onRemove = {
                                customRelays = customRelays.toMutableList().also { it.removeAt(idx) }
                            }
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            editingRelayIndex = null
                            showRelayDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("  Add Custom Iroh Relay (URL + Auth Key)")
                    }
                }
            }

            // 3. Peer Discovery
            SectionCard(title = "Peer Discovery") {
                ToggleRow(
                    title = "Local LAN mDNS Discovery",
                    subtitle = "Automatically find peers on the same Wi-Fi with zero internet.",
                    checked = enableMdns,
                    onCheckedChange = { enableMdns = it }
                )
                ToggleRow(
                    title = "Public Pkarr / DNS Lookup (iroh.link)",
                    subtitle = "Publishes & resolves your active relay/IP via HTTPS Pkarr + DNS so peers on cellular or different Wi-Fi networks can find you.",
                    checked = enablePublicDns,
                    onCheckedChange = { enablePublicDns = it }
                )
                OutlinedTextField(
                    value = customPkarrUrl,
                    onValueChange = { customPkarrUrl = it },
                    label = { Text("Optional Custom Pkarr Publisher URL (https://…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 4. Pluggable Signaling & Ringing Relays
            SectionCard(title = "Serverless Signaling / Ringing Relays") {
                if (signalingEndpoints.isEmpty()) {
                    Text(
                        text = "None configured — Kybercall will dial peers directly over Iroh QUIC without external signaling relays.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                } else {
                    signalingEndpoints.forEachIndexed { idx, ep ->
                        val kindLabel = when (ep.kind) {
                            FfiSignalingBackendKind.NOSTR_RELAY -> "Nostr"
                            FfiSignalingBackendKind.CUSTOM_WEB_SOCKET_RELAY -> "WebSocket"
                            FfiSignalingBackendKind.DIRECT_PEER_ONLY -> "Direct"
                        }
                        val headerSummary = if (ep.customHeaders.isEmpty()) {
                            "No custom headers"
                        } else {
                            "${ep.customHeaders.size} custom header(s)"
                        }
                        EndpointRow(
                            title = "${ep.label.ifBlank { kindLabel }} ($kindLabel)",
                            url = ep.url,
                            subtitle = headerSummary,
                            enabled = ep.enabled,
                            probe = probeResults[ep.url],
                            onToggle = { on ->
                                signalingEndpoints = signalingEndpoints.toMutableList().also {
                                    it[idx] = ep.copy(enabled = on)
                                }
                            },
                            onEdit = {
                                editingSignalingIndex = idx
                                showSignalingDialog = true
                            },
                            onProbe = {
                                scope.launch {
                                    probeResults[ep.url] = onProbeEndpoint(
                                        ep.url,
                                        ep.kind,
                                        null,
                                        null,
                                        ep.customHeaders
                                    )
                                }
                            },
                            onRemove = {
                                signalingEndpoints = signalingEndpoints.toMutableList().also { it.removeAt(idx) }
                            }
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        editingSignalingIndex = null
                        showSignalingDialog = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("  Add Nostr or WebSocket Signaling Relay")
                }
            }

            // 5. Privacy & Routing
            SectionCard(title = "Privacy & Proxy Routing") {
                ToggleRow(
                    title = "Force Relay Only (Hide IP Address)",
                    subtitle = "Prevents direct peer-to-peer UDP hole-punching so peers cannot see your IP (requires an enabled Iroh relay).",
                    checked = forceRelayOnly,
                    onCheckedChange = { forceRelayOnly = it }
                )
                OutlinedTextField(
                    value = socks5Proxy,
                    onValueChange = { socks5Proxy = it },
                    label = { Text("Optional SOCKS5 Proxy (e.g. socks5h://127.0.0.1:9050)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (feedback != null) {
                Text(
                    text = feedback!!,
                    color = if (isError) KybercallCrimson else cs.primary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            // 6. Save & Hot-Reload + Export/Delete Actions
            Button(
                onClick = {
                    val edited = buildEditedProfile()
                    scope.launch {
                        onSaveAndApply(edited, true)
                            .onSuccess {
                                feedback = "Saved & hot-reloaded '${edited.name}' live with zero restart."
                                isError = false
                            }
                            .onFailure {
                                feedback = it.message ?: "Validation failed"
                                isError = true
                            }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Default.Save, contentDescription = null)
                Text("  Save & Hot-Reload Now")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        exportIncludeSecrets = false
                        exportDialogUri = null
                        showExportDialogProfileId = editingProfile.id
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.QrCode2, contentDescription = null)
                    Text("  Export QR/URI")
                }

                if (editingProfile.id != "default-lan") {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                onDeleteProfile(editingProfile.id)
                                    .onSuccess {
                                        feedback = "Deleted profile"
                                        isError = false
                                    }
                                    .onFailure {
                                        feedback = it.message
                                        isError = true
                                    }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = KybercallCrimson)
                        Text("  Delete", color = KybercallCrimson)
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showRelayDialog) {
        val existing = editingRelayIndex?.let { customRelays.getOrNull(it) }
        EditIrohRelayDialog(
            initial = existing,
            onDismiss = {
                showRelayDialog = false
                editingRelayIndex = null
            },
            onSave = { updated ->
                val idx = editingRelayIndex
                customRelays = if (idx != null && idx in customRelays.indices) {
                    customRelays.toMutableList().also { it[idx] = updated }
                } else {
                    customRelays + updated
                }
                showRelayDialog = false
                editingRelayIndex = null
            }
        )
    }

    if (showSignalingDialog) {
        val existing = editingSignalingIndex?.let { signalingEndpoints.getOrNull(it) }
        EditSignalingEndpointDialog(
            initial = existing,
            onDismiss = {
                showSignalingDialog = false
                editingSignalingIndex = null
            },
            onSave = { updated ->
                val idx = editingSignalingIndex
                signalingEndpoints = if (idx != null && idx in signalingEndpoints.indices) {
                    signalingEndpoints.toMutableList().also { it[idx] = updated }
                } else {
                    signalingEndpoints + updated
                }
                showSignalingDialog = false
                editingSignalingIndex = null
            }
        )
    }

    if (showExportDialogProfileId != null && exportDialogUri != null) {
        val uri = exportDialogUri!!
        val bmp = remember(uri) { QrCodeUtils.encodeTextToBitmap(uri, 640) }
        AlertDialog(
            onDismissRequest = {
                showExportDialogProfileId = null
                exportDialogUri = null
            },
            title = { Text("Share Network Profile") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (bmp != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White)
                                .padding(10.dp)
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "kybercall-net QR",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    ToggleRow(
                        title = "Include Auth Keys & Tokens",
                        subtitle = "Off by default so API keys aren't accidentally shared.",
                        checked = exportIncludeSecrets,
                        onCheckedChange = { exportIncludeSecrets = it }
                    )
                    Text(
                        text = "Scan on another device or copy the portable kybercall-net:// URI.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Kybercall Network Profile", uri))
                    feedback = if (exportIncludeSecrets) {
                        "Copied kybercall-net:// URI (with auth keys)"
                    } else {
                        "Copied kybercall-net:// URI (auth keys stripped)"
                    }
                    isError = false
                    showExportDialogProfileId = null
                    exportDialogUri = null
                }) { Text("Copy URI") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showExportDialogProfileId = null
                    exportDialogUri = null
                }) { Text("Close") }
            }
        )
    }

    if (showImportDialog) {
        ImportProfileDialog(
            initialText = initialImportUri.orEmpty(),
            onDismiss = { showImportDialog = false },
            onImport = { text ->
                scope.launch {
                    onImportProfile(text)
                        .onSuccess { imported ->
                            loadIntoEditor(imported)
                            feedback = "Imported '${imported.name}'. Tap Save & Hot-Reload to activate."
                            isError = false
                            showImportDialog = false
                        }
                        .onFailure {
                            feedback = it.message ?: "Invalid profile URI or JSON"
                            isError = true
                        }
                }
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    KybercallGlassCard(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun EndpointRow(
    title: String,
    url: String,
    subtitle: String,
    enabled: Boolean,
    probe: FfiEndpointProbeResult?,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onProbe: () -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .kybercallGlass(shape = RoundedCornerShape(14.dp), elevated = true)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(url, style = MaterialTheme.typography.labelSmall, color = cs.secondary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Default.Key,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant
                    )
                }
            }
            Switch(checked = enabled, onCheckedChange = onToggle)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (probe != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (probe.reachable) cs.primary else KybercallCrimson)
                    )
                    Text(
                        text = if (probe.reachable) {
                            "${probe.detail} (${probe.rttMs ?: 0} ms)"
                        } else {
                            probe.detail
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (probe.reachable) cs.primary else KybercallAmber
                    )
                }
            } else {
                Text(
                    text = "Not probed",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
            Row {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit Auth & Options", tint = cs.primary)
                }
                IconButton(onClick = onProbe) {
                    Icon(Icons.Default.NetworkCheck, contentDescription = "Probe Latency", tint = cs.secondary)
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove", tint = KybercallCrimson)
                }
            }
        }
    }
}

@Composable
private fun EditIrohRelayDialog(
    initial: FfiRelayServer?,
    onDismiss: () -> Unit,
    onSave: (FfiRelayServer) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial?.url ?: "https://") }
    var authMode by remember(initial) { mutableStateOf(initial?.authMode ?: FfiRelayAuthMode.NONE) }
    var authSecret by remember(initial) { mutableStateOf(initial?.authSecret.orEmpty()) }
    var showSecret by remember { mutableStateOf(false) }
    var quicPortInput by remember(initial) {
        mutableStateOf(initial?.quicPort?.toString().orEmpty())
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Custom Iroh Relay" else "Edit Custom Iroh Relay") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Label (e.g. n0 Shared Relay)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Relay URL (https://…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Authentication", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = authMode == FfiRelayAuthMode.NONE,
                        onClick = { authMode = FfiRelayAuthMode.NONE },
                        label = { Text("None") }
                    )
                    FilterChip(
                        selected = authMode == FfiRelayAuthMode.IROH_SERVICES_API_KEY,
                        onClick = { authMode = FfiRelayAuthMode.IROH_SERVICES_API_KEY },
                        label = { Text("Iroh API Key") }
                    )
                    FilterChip(
                        selected = authMode == FfiRelayAuthMode.BEARER_TOKEN,
                        onClick = { authMode = FfiRelayAuthMode.BEARER_TOKEN },
                        label = { Text("Bearer Token") }
                    )
                }

                if (authMode != FfiRelayAuthMode.NONE) {
                    OutlinedTextField(
                        value = authSecret,
                        onValueChange = { value ->
                            authSecret = value
                            // Auto-switch to Iroh API Key if the user pastes a services... ticket
                            if (value.trim().startsWith("services") && authMode == FfiRelayAuthMode.BEARER_TOKEN) {
                                authMode = FfiRelayAuthMode.IROH_SERVICES_API_KEY
                            }
                            validationError = null
                        },
                        label = {
                            Text(
                                if (authMode == FfiRelayAuthMode.IROH_SERVICES_API_KEY) {
                                    "Iroh Services API Key (services…)"
                                } else {
                                    "Bearer Auth Token"
                                }
                            )
                        },
                        visualTransformation = if (showSecret) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showSecret = !showSecret }) {
                                Icon(
                                    imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showSecret) "Hide secret" else "Show secret"
                                )
                            }
                        },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = if (authMode == FfiRelayAuthMode.IROH_SERVICES_API_KEY) {
                            "Used locally on-device to mint a scoped Ed25519 relay token for n0 Shared/Dedicated relays. Your API key is never transmitted."
                        } else {
                            "Sent in the 'Authorization: Bearer <token>' header during the relay WebSocket handshake."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = quicPortInput,
                    onValueChange = {
                        quicPortInput = it
                        validationError = null
                    },
                    label = { Text("Optional QAD UDP Port (blank=7842, 0=HTTPS-only)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (validationError != null) {
                    Text(
                        text = validationError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = KybercallCrimson
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedUrl = url.trim()
                    if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
                        validationError = "Relay URL must start with https:// or http://"
                        return@TextButton
                    }
                    val trimmedSecret = authSecret.trim().takeIf { it.isNotEmpty() }
                    if (authMode != FfiRelayAuthMode.NONE && trimmedSecret == null) {
                        validationError = "Enter an API key or bearer token, or switch Auth to None"
                        return@TextButton
                    }
                    val parsedPort = try {
                        RelayConfigHelpers.parseQuicPortInput(quicPortInput)
                    } catch (e: IllegalArgumentException) {
                        validationError = e.message
                        return@TextButton
                    }
                    onSave(
                        FfiRelayServer(
                            url = trimmedUrl,
                            name = name.trim().ifBlank { "Custom Relay" },
                            enabled = initial?.enabled ?: true,
                            authMode = authMode,
                            authSecret = if (authMode == FfiRelayAuthMode.NONE) null else trimmedSecret,
                            quicPort = parsedPort,
                        )
                    )
                }
            ) { Text(if (initial == null) "Add" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun EditSignalingEndpointDialog(
    initial: FfiSignalingEndpoint?,
    onDismiss: () -> Unit,
    onSave: (FfiSignalingEndpoint) -> Unit,
) {
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial?.url ?: "wss://") }
    var kind by remember(initial) { mutableStateOf(initial?.kind ?: FfiSignalingBackendKind.NOSTR_RELAY) }
    var headersText by remember(initial) {
        mutableStateOf(
            initial?.customHeaders?.let { RelayConfigHelpers.formatCustomHeadersText(it) }.orEmpty()
        )
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Signaling Relay" else "Edit Signaling Relay") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = kind == FfiSignalingBackendKind.NOSTR_RELAY,
                        onClick = { kind = FfiSignalingBackendKind.NOSTR_RELAY },
                        label = { Text("Nostr") }
                    )
                    FilterChip(
                        selected = kind == FfiSignalingBackendKind.CUSTOM_WEB_SOCKET_RELAY,
                        onClick = { kind = FfiSignalingBackendKind.CUSTOM_WEB_SOCKET_RELAY },
                        label = { Text("WebSocket") }
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Endpoint URL (wss://…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = headersText,
                    onValueChange = {
                        headersText = it
                        validationError = null
                    },
                    label = { Text("Optional HTTP Headers (Name: Value per line)") },
                    placeholder = { Text("Authorization: Bearer your-key\nX-API-Key: secret") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                if (validationError != null) {
                    Text(
                        text = validationError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = KybercallCrimson
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedUrl = url.trim()
                    if (!trimmedUrl.startsWith("wss://") && !trimmedUrl.startsWith("ws://")) {
                        validationError = "Signaling URL must start with wss:// or ws://"
                        return@TextButton
                    }
                    val parsedHeaders = try {
                        RelayConfigHelpers.parseCustomHeadersText(headersText)
                    } catch (e: IllegalArgumentException) {
                        validationError = e.message
                        return@TextButton
                    }
                    onSave(
                        FfiSignalingEndpoint(
                            id = initial?.id ?: "sig-${UUID.randomUUID().toString().take(8)}",
                            kind = kind,
                            url = trimmedUrl,
                            label = label.trim().ifBlank { "Custom Relay" },
                            enabled = initial?.enabled ?: true,
                            customHeaders = parsedHeaders,
                        )
                    )
                }
            ) { Text(if (initial == null) "Add" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ImportProfileDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var input by remember { mutableStateOf(initialText) }
    var useScanner by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import Network Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (useScanner) {
                    CameraQrScanner(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        hint = "Scan kybercall-net:// QR",
                        onQrDecoded = {
                            input = it.text
                            useScanner = false
                            onImport(it.text)
                        }
                    )
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Paste kybercall-net:// URI or JSON") },
                    minLines = 3,
                    maxLines = 5
                )
                TextButton(onClick = { useScanner = !useScanner }) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                    Text(if (useScanner) "  Hide Camera Scanner" else "  Scan QR with Camera")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport(input) }, enabled = input.isNotBlank()) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
