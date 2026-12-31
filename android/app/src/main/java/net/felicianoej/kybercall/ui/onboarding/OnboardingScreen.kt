package net.felicianoej.kybercall.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import uniffi.kybercall_ffi.FfiLocalIdentity

@Composable
fun OnboardingScreen(
    localIdentity: FfiLocalIdentity?,
    strongBoxSupported: Boolean,
    onComplete: (displayName: String, alwaysReachable: Boolean) -> Unit,
) {
    var displayName by remember(localIdentity?.displayName) {
        mutableStateOf(localIdentity?.displayName ?: "")
    }
    var alwaysReachable by remember { mutableStateOf(false) }
    var viewingLegalDoc by remember { mutableStateOf<net.felicianoej.kybercall.ui.settings.LegalDocumentType?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            )
            Column {
                Text(
                    text = "Kybercall",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Serverless P2P Voice & Video · Signal PQXDH",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Text(
            text = "No phone number, email, or central account required. Your cryptographic Signal identity and post-quantum Kyber-1024 prekeys were generated locally on this device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        InfoPillCard(
            icon = Icons.Default.Lock,
            title = if (strongBoxSupported) "StrongBox Hardware-Backed Vault" else "Android TEE Hardware-Backed Vault",
            body = "All Signal ratchet states, contacts, and network profiles are encrypted locally with SQLCipher AES-256."
        )

        InfoPillCard(
            icon = Icons.Default.WifiTethering,
            title = "Zero Hardcoded Servers by Default",
            body = "Kybercall starts in Zero-Server mode (direct IP + local Wi-Fi mDNS). You can add, probe, and hot-reload custom Iroh relays, Nostr relays, WebSockets, or SOCKS5 proxies anytime in Network Connections."
        )

        if (localIdentity != null) {
            net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "YOUR LOCAL CRYPTOGRAPHIC PEER ID",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = localIdentity.peerId.take(44) + "…",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        OutlinedTextField(
            value = displayName,
            onValueChange = { displayName = it },
            label = { Text("Local Display Name (shown in your QR Contact Card)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Always-Reachable Mode (No FCM)",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Runs a quiet foreground listener so peers can ring you while the app is minimized, without Google push servers.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = alwaysReachable,
                    onCheckedChange = { alwaysReachable = it }
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Button(
            onClick = { onComplete(displayName.ifBlank { "Kybercall Peer" }, alwaysReachable) },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("Enter Kybercall")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.TextButton(
                onClick = { viewingLegalDoc = net.felicianoej.kybercall.ui.settings.LegalDocumentType.PRIVACY }
            ) {
                Text("Privacy Policy", style = MaterialTheme.typography.labelMedium)
            }
            Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.TextButton(
                onClick = { viewingLegalDoc = net.felicianoej.kybercall.ui.settings.LegalDocumentType.TERMS }
            ) {
                Text("Terms of Use", style = MaterialTheme.typography.labelMedium)
            }
            Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.TextButton(
                onClick = { viewingLegalDoc = net.felicianoej.kybercall.ui.settings.LegalDocumentType.VALUES }
            ) {
                Text("Values", style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    val openDoc = viewingLegalDoc
    if (openDoc != null) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { viewingLegalDoc = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                net.felicianoej.kybercall.ui.settings.LegalDocumentsScreen(
                    initialDocument = openDoc,
                    onBack = { viewingLegalDoc = null },
                )
            }
        }
    }
}

@Composable
private fun InfoPillCard(
    icon: ImageVector,
    title: String,
    body: String,
) {
    net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
