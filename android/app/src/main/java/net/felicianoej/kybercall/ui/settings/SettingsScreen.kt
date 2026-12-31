package net.felicianoej.kybercall.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import net.felicianoej.kybercall.logging.KybercallLogConfig
import net.felicianoej.kybercall.media.MediaPolicyEvaluator
import net.felicianoej.kybercall.media.KybercallMediaConfig
import net.felicianoej.kybercall.security.KybercallSecurityConfig
import net.felicianoej.kybercall.security.SecurityPolicyEvaluator
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.KybercallThemeConfig
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors
import uniffi.kybercall_ffi.FfiLocalIdentity
import uniffi.kybercall_ffi.FfiNetworkProfile
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    localIdentity: FfiLocalIdentity?,
    activeProfile: FfiNetworkProfile?,
    themeConfig: KybercallThemeConfig,
    securityConfig: KybercallSecurityConfig,
    mediaConfig: KybercallMediaConfig,
    alwaysReachable: Boolean,
    strongBoxSupported: Boolean,
    rustVersion: String,
    logConfig: KybercallLogConfig,
    logDiskSizeBytes: Long,
    onUpdateDisplayName: (String) -> Unit,
    onToggleAlwaysReachable: (Boolean) -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onOpenStorageMedia: () -> Unit,
    onOpenGuides: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenNetworkConnections: () -> Unit,
    onOpenDeveloperLogs: () -> Unit,
    onOpenLoopbackDiagnostic: () -> Unit,
    onOpenLegal: (LegalDocumentType) -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var nameInput by remember(localIdentity?.displayName) {
        mutableStateOf(localIdentity?.displayName.orEmpty())
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = cs.onBackground,
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = { Text("Settings") },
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // How-To Guides (Everyday & Technical)
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = cs.primary)
                        Text("How-To Guides & Setup Help", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    }
                    Text(
                        text = "Step-by-step Everyday Guide (plain English) and Technical Deep-Dive covering relays, groups, voice notes, files, biometrics, and self-destruct.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    Button(
                        onClick = onOpenGuides,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                        Text("  Open In-App Guides")
                    }
                }
            }

            // Security, Biometrics & Self-Destruct
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = cs.primary)
                        Text("Security, Biometrics & Self-Destruct", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    }
                    val lockSummary = buildString {
                        append(
                            if (securityConfig.biometricLockEnabled) {
                                "Biometric Lock ON (${SecurityPolicyEvaluator.formatAutoLockLabel(securityConfig.autoLockTimeoutSeconds)})"
                            } else {
                                "Biometric Lock OFF"
                            }
                        )
                        if (securityConfig.blockScreenshots) append(" · Screenshots Blocked")
                        if (securityConfig.maxFailedUnlocksBeforeWipe > 0) {
                            append(" · Wipe after ${securityConfig.maxFailedUnlocksBeforeWipe} tries")
                        }
                        if (securityConfig.inactivityWipeDays > 0) {
                            append(" · ${securityConfig.inactivityWipeDays}d auto-wipe")
                        }
                    }
                    Text(
                        text = lockSummary,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onOpenSecuritySettings,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Fingerprint, contentDescription = null)
                        Text("  Biometric Lock & Self-Destruct Wipe")
                    }
                }
            }

            // Storage, Files & Media Quality
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Storage, contentDescription = null, tint = cs.primary)
                        Text("Storage, Files & Media Quality", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    }
                    val mediaSummary = buildString {
                        append("Photos: ${mediaConfig.photoSendQuality.shortLabel}")
                        append(if (mediaConfig.stripExifMetadata) " · EXIF Stripped" else " · Keep EXIF")
                        append(" · Wi-Fi Auto-DL: ${MediaPolicyEvaluator.formatAutoDownloadLabel(mediaConfig.autoDownloadWifiMb)}")
                        if (mediaConfig.incomingPreference.wireCode != 0) {
                            append(" · Hint: ${mediaConfig.incomingPreference.shortLabel}")
                        }
                    }
                    Text(
                        text = mediaSummary,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onOpenStorageMedia,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Storage, contentDescription = null)
                        Text("  Photo Quality, Chunked Files & Vault Cache")
                    }
                }
            }

            // Appearance, Glass UI & Wallpapers
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary)
                        Text("Appearance, Glass & Wallpapers", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    }
                    val themeSummary = if (themeConfig.isPitchBlackOled) {
                        "OLED Pitch-Black · ${themeConfig.accentPreset.label} · Energy Saver"
                    } else {
                        "${themeConfig.surfaceMode.label} · ${themeConfig.accentPreset.label} · ${if (themeConfig.glassEnabled) "Glass UI On" else "Solid"} · ${themeConfig.backdropPreset.label}"
                    }
                    Text(
                        text = themeSummary,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onOpenAppearance,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Palette, contentDescription = null)
                        Text("  Customize Colors, Glass & Background")
                    }
                }
            }

            // Identity Section
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Local Cryptographic Identity", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Display Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onUpdateDisplayName(nameInput) },
                        enabled = nameInput.isNotBlank() && nameInput != localIdentity?.displayName
                    ) {
                        Text("Update Display Name")
                    }
                    if (localIdentity != null) {
                        Text(
                            text = "Peer ID: ${localIdentity.peerId}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant
                        )
                        Text(
                            text = "Iroh Endpoint ID: ${localIdentity.endpointIdHex}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant
                        )
                        Text(
                            text = "Signal Reg ID: ${localIdentity.registrationId} · Vault: ${
                                if (strongBoxSupported) "StrongBox Hardware" else "Android TEE Hardware"
                            }",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.secondary
                        )
                    }
                }
            }

            // Reachability & Network Connections
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Reachability & Decentralized Transport", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Always-Reachable Mode (No FCM)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Maintains an ongoing foreground listener for background serverless calls & messages.",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(checked = alwaysReachable, onCheckedChange = onToggleAlwaysReachable)
                    }

                    OutlinedButton(
                        onClick = onOpenNetworkConnections,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Hub, contentDescription = null)
                        Text("  Network Connections (${activeProfile?.name ?: "Default"})")
                    }
                }
            }

            // Developer & Diagnostics Section
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.BugReport, contentDescription = null, tint = cs.secondary)
                        Text("Developer", style = MaterialTheme.typography.titleMedium, color = cs.secondary)
                    }
                    val sizeSummary = when {
                        logDiskSizeBytes >= 1024L * 1024L ->
                            String.format(Locale.US, "%.1f MB", logDiskSizeBytes / (1024.0 * 1024.0))
                        logDiskSizeBytes >= 1024L ->
                            String.format(Locale.US, "%.1f KB", logDiskSizeBytes / 1024.0)
                        else -> "$logDiskSizeBytes B"
                    }
                    val maxMb = (logConfig.maxSizeBytes / (1024L * 1024L)).coerceAtLeast(1L)
                    Text(
                        text = if (logConfig.enabled) {
                            "Logging active · Level ${logConfig.minLevel.name} · $sizeSummary / ${maxMb} MB"
                        } else {
                            "Logging disabled · $sizeSummary stored"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = cs.onSurfaceVariant
                    )

                    OutlinedButton(
                        onClick = onOpenDeveloperLogs,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null)
                        Text("  Logs & Query Viewer")
                    }

                    OutlinedButton(
                        onClick = onOpenLoopbackDiagnostic,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null)
                        Text("  Hardware H.264 Loopback Diagnostic")
                    }
                }
            }

            // About, Privacy, Terms & Values
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        net.felicianoej.kybercall.ui.theme.KybercallLogoBadge(size = 38.dp)
                        Column {
                            Text("About, Privacy & Legal", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                            Text(
                                text = "Kybercall v$rustVersion · net.felicianoej.kybercall",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    Text(
                        text = "64-bit Android (arm64-v8a / x86_64 · 16 KB ELF aligned)",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    Text(
                        text = "Licensed under GNU AGPL-3.0-only · https://www.felicianoej.net/ · Powered by signalapp/libsignal (PQXDH + Double Ratchet + SPQR) and RFC 9605 SFrame over moq-lite-07 / Iroh QUIC.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onOpenLegal(LegalDocumentType.PRIVACY) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Privacy Policy", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { onOpenLegal(LegalDocumentType.TERMS) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Terms of Use", maxLines = 1)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onOpenLegal(LegalDocumentType.VALUES) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Our Values", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { onOpenLegal(LegalDocumentType.SECURITY) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Security Policy", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
