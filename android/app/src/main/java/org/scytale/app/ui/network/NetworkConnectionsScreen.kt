package org.scytale.app.ui.network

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
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.scytale.app.ui.components.CameraQrScanner
import org.scytale.app.ui.components.QrCodeUtils
import org.scytale.app.ui.theme.ScytaleAmber
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleCyan
import org.scytale.app.ui.theme.ScytaleEmerald
import uniffi.scytale_ffi.FfiDiscoveryConfig
import uniffi.scytale_ffi.FfiEndpointProbeResult
import uniffi.scytale_ffi.FfiIrohRelayPolicy
import uniffi.scytale_ffi.FfiNetworkProfile
import uniffi.scytale_ffi.FfiNetworkProfileEntry
import uniffi.scytale_ffi.FfiRelayServer
import uniffi.scytale_ffi.FfiSignalingBackendKind
import uniffi.scytale_ffi.FfiSignalingEndpoint
import uniffi.scytale_ffi.defaultZeroServerProfile
import java.util.UUID

/**
 * Runtime-extensible Server & Connection Manager.
 *
 * Allows configuring zero or arbitrarily many custom Iroh QUIC relays, Nostr (`wss://`) or
 * generic WebSocket signaling relays, custom Pkarr/DNS discovery publishers, Force-Relay IP
 * privacy, optional Tor/Orbot SOCKS5 proxies, live RTT probing, zero-restart hot-reloading,
 * and portable `scytale-net://` QR/JSON profile sharing — with zero hardcoded build-time servers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkConnectionsScreen(
    profiles: List<FfiNetworkProfileEntry>,
    activeProfile: FfiNetworkProfile?,
    initialImportUri: String? = null,
    onSaveAndApply: suspend (FfiNetworkProfile, Boolean) -> Result<Unit>,
    onActivateProfile: suspend (String) -> Result<FfiNetworkProfile>,
    onDeleteProfile: suspend (String) -> Result<Unit>,
    onImportProfile: suspend (String) -> Result<FfiNetworkProfile>,
    onExportProfileUri: suspend (String) -> Result<String>,
    onProbeEndpoint: suspend (String, FfiSignalingBackendKind?) -> FfiEndpointProbeResult,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var editingProfile by remember(activeProfile?.id) {
        mutableStateOf(activeProfile ?: defaultZeroServerProfile())
    }
    var relayPolicyMode by remember(editingProfile.id) {
        mutableStateOf(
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

    var showAddRelayDialog by remember { mutableStateOf(false) }
    var showAddSignalingDialog by remember { mutableStateOf(false) }
    var showExportDialogUri by remember { mutableStateOf<String?>(null) }
    var showImportDialog by remember { mutableStateOf(!initialImportUri.isNullOrBlank()) }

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Network Connections") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showImportDialog = true }) {
                        Icon(Icons.Default.QrCode2, contentDescription = "Import Profile", tint = ScytaleCyan)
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
            // 1. Profile Switcher Row
            Text("NETWORK PROFILES (HOT-RELOADABLE)", style = MaterialTheme.typography.labelSmall, color = ScytaleCyan)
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
                                            feedback = "Active profile: ${it.name}"
                                            isError = false
                                        }
                                        .onFailure {
                                            feedback = it.message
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
                                enablePublicDnsLookup = false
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
                    modifier = Modifier.fillMaxWidth(),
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
                        label = { Text("Default + Custom") }
                    )
                }

                if (relayPolicyMode == 0) {
                    Text(
                        text = "Direct IP and LAN Wi-Fi mDNS only. Zero external relay servers are contacted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    customRelays.forEachIndexed { idx, relay ->
                        EndpointRow(
                            title = relay.name.ifBlank { "Iroh Relay" },
                            url = relay.url,
                            enabled = relay.enabled,
                            probe = probeResults[relay.url],
                            onToggle = { on ->
                                customRelays = customRelays.toMutableList().also {
                                    it[idx] = relay.copy(enabled = on)
                                }
                            },
                            onProbe = {
                                scope.launch {
                                    probeResults[relay.url] = onProbeEndpoint(relay.url, null)
                                }
                            },
                            onRemove = {
                                customRelays = customRelays.toMutableList().also { it.removeAt(idx) }
                            }
                        )
                    }
                    OutlinedButton(
                        onClick = { showAddRelayDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("  Add Custom Iroh Relay (https://)")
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
                    title = "Public Pkarr / DNS Lookup",
                    subtitle = "Optional decentralized public endpoint resolution over DNS.",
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
                        text = "None configured — Scytale will dial peers directly over Iroh QUIC without external signaling relays.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    signalingEndpoints.forEachIndexed { idx, ep ->
                        val kindLabel = when (ep.kind) {
                            FfiSignalingBackendKind.NOSTR_RELAY -> "Nostr"
                            FfiSignalingBackendKind.CUSTOM_WEB_SOCKET_RELAY -> "WebSocket"
                            FfiSignalingBackendKind.DIRECT_PEER_ONLY -> "Direct"
                        }
                        EndpointRow(
                            title = "${ep.label.ifBlank { kindLabel }} ($kindLabel)",
                            url = ep.url,
                            enabled = ep.enabled,
                            probe = probeResults[ep.url],
                            onToggle = { on ->
                                signalingEndpoints = signalingEndpoints.toMutableList().also {
                                    it[idx] = ep.copy(enabled = on)
                                }
                            },
                            onProbe = {
                                scope.launch {
                                    probeResults[ep.url] = onProbeEndpoint(ep.url, ep.kind)
                                }
                            },
                            onRemove = {
                                signalingEndpoints = signalingEndpoints.toMutableList().also { it.removeAt(idx) }
                            }
                        )
                    }
                }
                OutlinedButton(
                    onClick = { showAddSignalingDialog = true },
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
                    color = if (isError) ScytaleCrimson else ScytaleEmerald,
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
                        scope.launch {
                            onExportProfileUri(editingProfile.id)
                                .onSuccess { showExportDialogUri = it }
                                .onFailure {
                                    feedback = "Save this profile first before exporting."
                                    isError = true
                                }
                        }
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
                        Icon(Icons.Default.Delete, contentDescription = null, tint = ScytaleCrimson)
                        Text("  Delete", color = ScytaleCrimson)
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showAddRelayDialog) {
        AddIrohRelayDialog(
            onDismiss = { showAddRelayDialog = false },
            onAdd = { name, url ->
                customRelays = customRelays + FfiRelayServer(url = url.trim(), name = name.trim(), enabled = true)
                showAddRelayDialog = false
            }
        )
    }

    if (showAddSignalingDialog) {
        AddSignalingEndpointDialog(
            onDismiss = { showAddSignalingDialog = false },
            onAdd = { label, url, kind ->
                signalingEndpoints = signalingEndpoints + FfiSignalingEndpoint(
                    id = "sig-${UUID.randomUUID().toString().take(8)}",
                    kind = kind,
                    url = url.trim(),
                    label = label.trim(),
                    enabled = true
                )
                showAddSignalingDialog = false
            }
        )
    }

    if (showExportDialogUri != null) {
        val uri = showExportDialogUri!!
        val bmp = remember(uri) { QrCodeUtils.encodeTextToBitmap(uri, 640) }
        AlertDialog(
            onDismissRequest = { showExportDialogUri = null },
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
                                contentDescription = "scytale-net QR",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Text(
                        text = "Scan on another device or copy the portable scytale-net:// URI.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Scytale Network Profile", uri))
                    feedback = "Copied scytale-net:// URI"
                    isError = false
                    showExportDialogUri = null
                }) { Text("Copy URI") }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialogUri = null }) { Text("Close") }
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
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ScytaleEmerald)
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
    enabled: Boolean,
    probe: FfiEndpointProbeResult?,
    onToggle: (Boolean) -> Unit,
    onProbe: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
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
                Text(url, style = MaterialTheme.typography.labelSmall, color = ScytaleCyan)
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
                            .background(if (probe.reachable) ScytaleEmerald else ScytaleCrimson)
                    )
                    Text(
                        text = if (probe.reachable) {
                            "OK (${probe.rttMs ?: 0} ms)"
                        } else {
                            probe.detail
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (probe.reachable) ScytaleEmerald else ScytaleAmber
                    )
                }
            } else {
                Text(
                    text = "Not probed",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
            Row {
                IconButton(onClick = onProbe) {
                    Icon(Icons.Default.NetworkCheck, contentDescription = "Probe Latency", tint = ScytaleCyan)
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove", tint = ScytaleCrimson)
                }
            }
        }
    }
}

@Composable
private fun AddIrohRelayDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, url: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Custom Iroh Relay") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Label (e.g. Home Lab Relay)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Relay URL (https://relay.example.org)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(name.ifBlank { "Custom Relay" }, url) },
                enabled = url.startsWith("http://") || url.startsWith("https://")
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun AddSignalingEndpointDialog(
    onDismiss: () -> Unit,
    onAdd: (label: String, url: String, kind: FfiSignalingBackendKind) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("wss://") }
    var kind by remember { mutableStateOf(FfiSignalingBackendKind.NOSTR_RELAY) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Signaling Relay") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    singleLine = true
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Endpoint URL (wss://…)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(label.ifBlank { "Custom Relay" }, url, kind) },
                enabled = url.startsWith("wss://") || url.startsWith("ws://")
            ) { Text("Add") }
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
                        hint = "Scan scytale-net:// QR",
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
                    label = { Text("Paste scytale-net:// URI or JSON") },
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
