package net.felicianoej.kybercall.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.felicianoej.kybercall.media.IncomingMediaPreference
import net.felicianoej.kybercall.media.MediaPolicyEvaluator
import net.felicianoej.kybercall.media.PhotoSendQuality
import net.felicianoej.kybercall.media.KybercallMediaConfig
import net.felicianoej.kybercall.media.StorageUsageSnapshot
import net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors

private val WIFI_AUTO_DL_OPTIONS = listOf(0, 5, 15, 25, 50, 100)
private val CELLULAR_AUTO_DL_OPTIONS = listOf(0, 2, 5, 15, 25)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StorageMediaSettingsScreen(
    config: KybercallMediaConfig,
    onMeasureStorage: () -> StorageUsageSnapshot,
    onUpdateConfig: ((KybercallMediaConfig) -> KybercallMediaConfig) -> Unit,
    onShredExportCacheNow: () -> Int,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    var usage by remember { mutableStateOf<StorageUsageSnapshot?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick, context) {
        usage = withContext(Dispatchers.IO) { onMeasureStorage() }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = cs.onBackground,
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = { Text("Storage, Files & Media Quality") },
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
            // Option 1: Outgoing Photo Send Quality & EXIF Privacy
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.HighQuality, contentDescription = null, tint = cs.primary)
                        Text(
                            "Default Outgoing Photo Quality",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "Applies when sending photos from the Photo picker. You can also override Standard, HD, or Original per photo right in the chat preview bar.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PhotoSendQuality.entries.forEach { preset ->
                            FilterChip(
                                selected = config.photoSendQuality == preset,
                                onClick = { onUpdateConfig { it.copy(photoSendQuality = preset) } },
                                label = { Text(preset.shortLabel) },
                            )
                        }
                    }
                    Text(
                        text = "${config.photoSendQuality.label} — ${config.photoSendQuality.subtitle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.secondary,
                    )

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Strip EXIF / GPS metadata", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Removes GPS coordinates, camera model, and timestamps. On Original JPEGs, strips metadata losslessly without recompressing pixels.",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = config.stripExifMetadata,
                            onCheckedChange = { checked ->
                                onUpdateConfig { it.copy(stripExifMetadata = checked) }
                            }
                        )
                    }
                }
            }

            // Option 3: Peer Media Quality Hints (Advisory Negotiation)
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = null, tint = cs.primary)
                        Text(
                            "Peer Quality Hints (Two-Way Preference)",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "What photo quality should contacts default to when sending pictures to this device? Shared end-to-end over Signal Protocol.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IncomingMediaPreference.entries.forEach { pref ->
                            FilterChip(
                                selected = config.incomingPreference == pref,
                                onClick = { onUpdateConfig { it.copy(incomingPreference = pref) } },
                                label = { Text(pref.shortLabel) },
                            )
                        }
                    }
                    Text(
                        text = "${config.incomingPreference.label} — ${config.incomingPreference.subtitle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.secondary,
                    )

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Respect peer photo preferences", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "When a contact prefers Standard, HD, or Original, auto-select that chip when staging photos to them (still 1-tap overridable).",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = config.respectPeerQualityHint,
                            onCheckedChange = { checked ->
                                onUpdateConfig { it.copy(respectPeerQualityHint = checked) }
                            }
                        )
                    }
                }
            }

            // Option 2: Chunked E2EE File Transfer & Receiver Auto-Download Policy
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, tint = cs.primary)
                        Text(
                            "Large E2EE File Auto-Download",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "Files over 4 MB (up to 100 MB) are sent as tiny Signal File Offers with a preview thumbnail and pulled directly over QUIC (/kybercall/file/1) using 256 KiB AES-256-GCM chunks + SHA-256 verification.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )

                    Text(
                        text = "Auto-download on Wi-Fi (Unmetered): ${MediaPolicyEvaluator.formatAutoDownloadLabel(config.autoDownloadWifiMb)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WIFI_AUTO_DL_OPTIONS.forEach { mb ->
                            FilterChip(
                                selected = config.autoDownloadWifiMb == mb,
                                onClick = { onUpdateConfig { it.copy(autoDownloadWifiMb = mb) } },
                                label = { Text(if (mb == 0) "Ask" else "${mb} MB") },
                            )
                        }
                    }

                    Text(
                        text = "Auto-download on Cellular (Metered): ${MediaPolicyEvaluator.formatAutoDownloadLabel(config.autoDownloadCellularMb)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CELLULAR_AUTO_DL_OPTIONS.forEach { mb ->
                            FilterChip(
                                selected = config.autoDownloadCellularMb == mb,
                                onClick = { onUpdateConfig { it.copy(autoDownloadCellularMb = mb) } },
                                label = { Text(if (mb == 0) "Ask" else "${mb} MB") },
                            )
                        }
                    }
                }
            }

            // Encrypted Vault Storage & Export Cache Hygiene
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Storage, contentDescription = null, tint = cs.primary)
                        Text(
                            "Encrypted Storage & Cache Hygiene",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "All photos, voice notes, and files remain encrypted inside Kybercall's app-private SQLCipher vault and AES-256-GCM e2ee_blobs/ folder by default—hidden from Android Gallery unless you tap Save to Device.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )

                    val snap = usage
                    if (snap != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            StorageStatRow(
                                label = "SQLCipher Vault DB",
                                value = ChatAttachmentHelpers.formatFileSize(snap.vaultDbBytes),
                            )
                            StorageStatRow(
                                label = "Encrypted Large Blobs (${snap.blobCount})",
                                value = ChatAttachmentHelpers.formatFileSize(snap.e2eeBlobsBytes),
                            )
                            StorageStatRow(
                                label = "Temporary Share / Staging Cache",
                                value = ChatAttachmentHelpers.formatFileSize(snap.exportCacheBytes),
                            )
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Auto-shred export cache on lock/background", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Overwrites & removes temporary plaintext copies created when opening or sharing files to external apps.",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = config.autoClearExportCache,
                            onCheckedChange = { checked ->
                                onUpdateConfig { it.copy(autoClearExportCache = checked) }
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            onShredExportCacheNow()
                            refreshTick++
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Default.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text("  Shred Temporary Export Cache Now")
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.PhotoLibrary,
                            contentDescription = null,
                            tint = cs.secondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Tip: Tap Save on any photo or file inside chat to copy it to Pictures/Kybercall or Downloads/Kybercall.",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun StorageStatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
