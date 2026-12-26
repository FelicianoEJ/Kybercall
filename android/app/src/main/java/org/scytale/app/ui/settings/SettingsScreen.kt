package org.scytale.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.scytale.app.ui.theme.ScytaleCyan
import org.scytale.app.ui.theme.ScytaleEmerald
import uniffi.scytale_ffi.FfiLocalIdentity
import uniffi.scytale_ffi.FfiNetworkProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    localIdentity: FfiLocalIdentity?,
    activeProfile: FfiNetworkProfile?,
    alwaysReachable: Boolean,
    strongBoxSupported: Boolean,
    rustVersion: String,
    onUpdateDisplayName: (String) -> Unit,
    onToggleAlwaysReachable: (Boolean) -> Unit,
    onOpenNetworkConnections: () -> Unit,
    onOpenLoopbackDiagnostic: () -> Unit,
    onBack: () -> Unit,
) {
    var nameInput by remember(localIdentity?.displayName) {
        mutableStateOf(localIdentity?.displayName.orEmpty())
    }

    Scaffold(
        topBar = {
            TopAppBar(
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
            // Identity Section
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Local Cryptographic Identity", style = MaterialTheme.typography.titleMedium, color = ScytaleEmerald)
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Iroh Endpoint ID: ${localIdentity.endpointIdHex}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Signal Reg ID: ${localIdentity.registrationId} · Vault: ${
                                if (strongBoxSupported) "StrongBox Hardware" else "Android TEE Hardware"
                            }",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = ScytaleCyan
                        )
                    }
                }
            }

            // Reachability & Network Connections
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Reachability & Decentralized Transport", style = MaterialTheme.typography.titleMedium, color = ScytaleEmerald)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Always-Reachable Mode (No FCM)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Maintains an ongoing foreground listener for background serverless calls.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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

                    OutlinedButton(
                        onClick = onOpenLoopbackDiagnostic,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null)
                        Text("  Hardware H.264 Loopback Diagnostic")
                    }
                }
            }

            // Licensing & Cryptography Attribution
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("About & License", style = MaterialTheme.typography.titleMedium, color = ScytaleEmerald)
                    Text(
                        text = "Scytale v$rustVersion · 64-bit Android (arm64-v8a / x86_64, 16 KB ELF aligned)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Licensed under GNU AGPL-3.0-only. Cryptography powered by signalapp/libsignal (PQXDH + Double Ratchet + SPQR) and RFC 9605 SFrame over moq-lite-07 / Iroh QUIC.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
