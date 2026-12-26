package org.scytale.app.ui.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.scytale.app.ui.theme.ScytaleAmber
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleCyan
import org.scytale.app.ui.theme.ScytaleEmerald
import uniffi.scytale_ffi.FfiCallLogEntry
import uniffi.scytale_ffi.FfiContactInfo
import uniffi.scytale_ffi.FfiIrohRelayPolicy
import uniffi.scytale_ffi.FfiNetworkProfile
import uniffi.scytale_ffi.FfiTrustState
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    contacts: List<FfiContactInfo>,
    callHistory: List<FfiCallLogEntry>,
    activeProfile: FfiNetworkProfile?,
    identityAlert: Pair<String, String>?,
    onVoiceCall: (FfiContactInfo) -> Unit,
    onVideoCall: (FfiContactInfo) -> Unit,
    onOpenSafetyNumber: (peerId: String) -> Unit,
    onOpenPairing: () -> Unit,
    onOpenNetworkConnections: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLoopbackTest: () -> Unit,
    onDismissIdentityAlert: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Scytale", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            text = "Signal PQXDH · RFC 9605 SFrame",
                            style = MaterialTheme.typography.labelSmall,
                            color = ScytaleEmerald
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenNetworkConnections) {
                        Icon(Icons.Default.Hub, contentDescription = "Network Connections", tint = ScytaleCyan)
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onOpenPairing,
                containerColor = ScytaleEmerald,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Default.QrCode2, contentDescription = "Pair Peer via QR")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Active NetworkProfile quick-access status strip
            ActiveNetworkStatusBar(
                profile = activeProfile,
                onClick = onOpenNetworkConnections
            )

            // Blocking identity key rotation warning banner
            if (identityAlert != null) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = ScytaleCrimson)
                            Text(
                                text = "Identity Key Changed!",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = "Calls with peer ${identityAlert.first.take(12)}… are blocked until you re-verify Safety Numbers.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onOpenSafetyNumber(identityAlert.first) }) {
                                Text("Verify Now")
                            }
                            TextButton(onClick = onDismissIdentityAlert) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }

            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.background
            ) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Contacts (${contacts.size})") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("History") })
            }

            if (selectedTab == 0) {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (contacts.isEmpty()) {
                        item {
                            EmptyContactsCard(
                                onOpenPairing = onOpenPairing,
                                onOpenLoopbackTest = onOpenLoopbackTest
                            )
                        }
                    } else {
                        items(contacts, key = { it.peerId }) { contact ->
                            ContactCard(
                                contact = contact,
                                onVoiceCall = { onVoiceCall(contact) },
                                onVideoCall = { onVideoCall(contact) },
                                onOpenSafetyNumber = { onOpenSafetyNumber(contact.peerId) }
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (callHistory.isEmpty()) {
                        item {
                            Text(
                                text = "No encrypted calls recorded yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        items(callHistory, key = { it.callId }) { log ->
                            val alias = contacts.firstOrNull { it.peerId == log.peerId }?.alias
                                ?: log.peerId.take(12)
                            CallHistoryRow(entry = log, alias = alias)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveNetworkStatusBar(
    profile: FfiNetworkProfile?,
    onClick: () -> Unit,
) {
    val summary = remember(profile) {
        if (profile == null) {
            "Initializing P2P transport…"
        } else {
            val relayCount = when (val p = profile.irohRelayPolicy) {
                is FfiIrohRelayPolicy.Disabled -> 0
                is FfiIrohRelayPolicy.CustomOnly -> p.relays.count { it.enabled }
                is FfiIrohRelayPolicy.DefaultPlusCustom -> p.relays.count { it.enabled }
            }
            val sigCount = profile.signalingEndpoints.count { it.enabled }
            val mode = when (profile.irohRelayPolicy) {
                is FfiIrohRelayPolicy.Disabled -> "Zero-Server"
                is FfiIrohRelayPolicy.CustomOnly -> "$relayCount Custom Relay(s)"
                is FfiIrohRelayPolicy.DefaultPlusCustom -> "Default + $relayCount Custom"
            }
            "${profile.name} · $mode · $sigCount Signaling"
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(ScytaleEmerald)
        )
        Text(
            text = summary,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "Configure",
            style = MaterialTheme.typography.labelMedium,
            color = ScytaleCyan
        )
    }
}

@Composable
private fun ContactCard(
    contact: FfiContactInfo,
    onVoiceCall: () -> Unit,
    onVideoCall: () -> Unit,
    onOpenSafetyNumber: () -> Unit,
) {
    val (badgeLabel, badgeColor) = when (contact.trustState) {
        FfiTrustState.VERIFIED -> "Verified" to ScytaleEmerald
        FfiTrustState.UNVERIFIED -> "Unverified" to ScytaleAmber
        FfiTrustState.IDENTITY_CHANGED -> "Identity Changed!" to ScytaleCrimson
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = contact.alias.take(1).uppercase(),
                    style = MaterialTheme.typography.titleMedium,
                    color = ScytaleEmerald
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = contact.alias,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor
                    )
                    Text(
                        text = "· ${contact.peerId.take(10)}…",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = onOpenSafetyNumber) {
                Icon(Icons.Default.VerifiedUser, contentDescription = "Safety Number", tint = badgeColor)
            }
            IconButton(onClick = onVoiceCall) {
                Icon(Icons.Default.Call, contentDescription = "Voice Call", tint = ScytaleEmerald)
            }
            IconButton(onClick = onVideoCall) {
                Icon(Icons.Default.Videocam, contentDescription = "Video Call", tint = ScytaleCyan)
            }
        }
    }
}

@Composable
private fun EmptyContactsCard(
    onOpenPairing: () -> Unit,
    onOpenLoopbackTest: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Pair Your First Peer", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "Tap the QR button to exchange serverless Signal PQXDH Contact Cards in person or over any link. Zero central server required.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onOpenPairing) {
                    Text("Open QR Pairing")
                }
                TextButton(onClick = onOpenLoopbackTest) {
                    Text("H.264 Loopback Test")
                }
            }
        }
    }
}

@Composable
private fun CallHistoryRow(entry: FfiCallLogEntry, alias: String) {
    val timeLabel = remember(entry.startedAtMs) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(entry.startedAtMs))
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (entry.outgoing) {
                    Icons.AutoMirrored.Filled.CallMade
                } else {
                    Icons.AutoMirrored.Filled.CallReceived
                },
                contentDescription = null,
                tint = if (entry.outgoing) ScytaleCyan else ScytaleEmerald
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(alias, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${if (entry.withVideo) "Video" else "Voice"} · ${entry.durationSecs}s · $timeLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = entry.outcome,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
