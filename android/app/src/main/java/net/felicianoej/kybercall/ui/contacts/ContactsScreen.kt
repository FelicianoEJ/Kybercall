package net.felicianoej.kybercall.ui.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.felicianoej.kybercall.ui.theme.LocalKybercallGlassStyle
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.kybercallGlass
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors
import uniffi.kybercall_ffi.FfiCallLogEntry
import uniffi.kybercall_ffi.FfiChatThreadSummary
import uniffi.kybercall_ffi.FfiContactInfo
import uniffi.kybercall_ffi.FfiGroupChat
import uniffi.kybercall_ffi.FfiIrohRelayPolicy
import uniffi.kybercall_ffi.FfiNetworkProfile
import uniffi.kybercall_ffi.FfiTrustState
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    contacts: List<FfiContactInfo>,
    groups: List<FfiGroupChat>,
    chatSummaries: Map<String, FfiChatThreadSummary>,
    callHistory: List<FfiCallLogEntry>,
    activeProfile: FfiNetworkProfile?,
    identityAlert: Pair<String, String>?,
    onOpenChat: (FfiContactInfo) -> Unit,
    onOpenGroup: (FfiGroupChat) -> Unit,
    onCreateGroup: (name: String, memberPeerIds: List<String>) -> Unit,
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
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val glass = LocalKybercallGlassStyle.current

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = cs.onBackground,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        net.felicianoej.kybercall.ui.theme.KybercallLogoBadge(size = 34.dp)
                        Column {
                            Text("Kybercall", style = MaterialTheme.typography.headlineSmall)
                            Text(
                                text = "Signal PQXDH · RFC 9605 SFrame",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = kybercallGlassTopBarColors()
            )
        },
        floatingActionButton = {
            val isGroupTab = selectedTab == 1
            FloatingActionButton(
                onClick = {
                    if (isGroupTab) showCreateGroupDialog = true else onOpenPairing()
                },
                containerColor = if (glass.isPitchBlackOled) Color.Black else cs.primary,
                contentColor = if (glass.isPitchBlackOled) cs.primary else cs.onPrimary,
                modifier = if (glass.isPitchBlackOled) {
                    Modifier.border(1.5.dp, cs.primary.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                } else {
                    Modifier
                }
            ) {
                Icon(
                    imageVector = if (isGroupTab) Icons.Default.GroupAdd else Icons.Default.QrCode2,
                    contentDescription = if (isGroupTab) "Create Encrypted Group" else "Pair Peer via QR"
                )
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
                    colors = CardDefaults.cardColors(containerColor = cs.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = KybercallCrimson)
                            Text(
                                text = "Identity Key Changed!",
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onErrorContainer
                            )
                        }
                        Text(
                            text = "Calls with peer ${identityAlert.first.take(12)}… are blocked until you re-verify Safety Numbers.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onErrorContainer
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
                containerColor = when {
                    glass.isPitchBlackOled -> Color.Black
                    glass.enabled -> glass.barFill.copy(alpha = glass.barFill.alpha * 0.72f)
                    else -> cs.surface
                }
            ) {
                val totalUnread = chatSummaries.values.sumOf { it.unreadCount.toInt() }
                val contactsTabTitle = if (totalUnread > 0) {
                    "Contacts · $totalUnread"
                } else {
                    "Contacts (${contacts.size})"
                }
                val groupUnread = groups.sumOf { it.unreadCount.toInt() }
                val groupsTabTitle = if (groupUnread > 0) {
                    "Groups · $groupUnread"
                } else {
                    "Groups (${groups.size})"
                }
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text(contactsTabTitle, maxLines = 1) })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text(groupsTabTitle, maxLines = 1) })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("History", maxLines = 1) })
            }

            when (selectedTab) {
                0 -> {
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
                                    chatSummary = chatSummaries[contact.peerId],
                                    onOpenChat = { onOpenChat(contact) },
                                    onVoiceCall = { onVoiceCall(contact) },
                                    onVideoCall = { onVideoCall(contact) },
                                    onOpenSafetyNumber = { onOpenSafetyNumber(contact.peerId) }
                                )
                            }
                        }
                    }
                }

                1 -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (groups.isEmpty()) {
                            item {
                                EmptyGroupsCard(
                                    hasContacts = contacts.isNotEmpty(),
                                    onCreateGroup = { showCreateGroupDialog = true },
                                    onOpenPairing = onOpenPairing
                                )
                            }
                        } else {
                            items(groups, key = { it.groupId }) { group ->
                                GroupChatCard(
                                    group = group,
                                    onOpenGroup = { onOpenGroup(group) }
                                )
                            }
                        }
                    }
                }

                else -> {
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
                                    color = cs.onSurfaceVariant,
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

    if (showCreateGroupDialog) {
        CreateGroupDialog(
            contacts = contacts,
            onCreate = { name, peerIds ->
                showCreateGroupDialog = false
                onCreateGroup(name, peerIds)
            },
            onDismiss = { showCreateGroupDialog = false }
        )
    }
}

@Composable
private fun GroupChatCard(
    group: FfiGroupChat,
    onOpenGroup: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    KybercallGlassCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenGroup)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(cs.secondary.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Group,
                    contentDescription = null,
                    tint = cs.secondary
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val unread = group.unreadCount.toInt()
                    if (unread > 0) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(cs.primary)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (unread > 99) "99+" else unread.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onPrimary
                            )
                        }
                    }
                }
                Text(
                    text = group.lastMessage.takeIf { it.isNotBlank() }
                        ?: "${group.memberPeerIds.size + 1} members · Serverless Signal mesh",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "${group.memberPeerIds.size + 1} ppl",
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary
            )
        }
    }
}

@Composable
private fun EmptyGroupsCard(
    hasContacts: Boolean,
    onCreateGroup: () -> Unit,
    onOpenPairing: () -> Unit,
) {
    KybercallGlassCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Serverless Encrypted Groups", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "Create private group chats with zero central servers. Messages, photos, and voice notes fan out directly over pairwise Signal PQXDH + Double Ratchet sessions and queue automatically if a member is offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hasContacts) {
                Button(onClick = onCreateGroup) {
                    Icon(Icons.Default.GroupAdd, contentDescription = null)
                    Text("  Create Group")
                }
            } else {
                TextButton(onClick = onOpenPairing) {
                    Text("Pair Contacts First")
                }
            }
        }
    }
}

@Composable
private fun CreateGroupDialog(
    contacts: List<FfiContactInfo>,
    onCreate: (String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var groupName by remember { mutableStateOf("") }
    val selectedIds = remember { mutableStateListOf<String>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Encrypted Group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = groupName,
                    onValueChange = { groupName = it },
                    label = { Text("Group Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (contacts.isEmpty()) {
                    Text(
                        "Pair at least one contact first to start a group chat.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "Select Paired Members",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        contacts.forEach { contact ->
                            val checked = contact.peerId in selectedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (checked) selectedIds.remove(contact.peerId)
                                        else selectedIds.add(contact.peerId)
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        if (isChecked && contact.peerId !in selectedIds) {
                                            selectedIds.add(contact.peerId)
                                        } else if (!isChecked) {
                                            selectedIds.remove(contact.peerId)
                                        }
                                    }
                                )
                                Text(contact.alias, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = groupName.isNotBlank() && selectedIds.isNotEmpty(),
                onClick = { onCreate(groupName.trim(), selectedIds.toList()) }
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun ActiveNetworkStatusBar(
    profile: FfiNetworkProfile?,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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
            .kybercallGlass(shape = RoundedCornerShape(14.dp), elevated = true)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(cs.primary)
        )
        Text(
            text = summary,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "Configure",
            style = MaterialTheme.typography.labelMedium,
            color = cs.secondary
        )
    }
}

@Composable
private fun ContactCard(
    contact: FfiContactInfo,
    chatSummary: FfiChatThreadSummary?,
    onOpenChat: () -> Unit,
    onVoiceCall: () -> Unit,
    onVideoCall: () -> Unit,
    onOpenSafetyNumber: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val (badgeLabel, badgeColor) = when (contact.trustState) {
        FfiTrustState.VERIFIED -> "Verified" to cs.primary
        FfiTrustState.UNVERIFIED -> "Unverified" to KybercallAmber
        FfiTrustState.IDENTITY_CHANGED -> "Key Changed!" to KybercallCrimson
    }
    val shortId = remember(contact.peerId) {
        if (contact.peerId.length > 18) {
            "${contact.peerId.take(10)}…${contact.peerId.takeLast(6)}"
        } else {
            contact.peerId
        }
    }

    KybercallGlassCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top row: tappable header opening encrypted chat + unread pill + trust status pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenChat),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = contact.alias.take(1).uppercase(),
                        style = MaterialTheme.typography.titleMedium,
                        color = badgeColor
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = contact.alias,
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        val unread = chatSummary?.unreadCount?.toInt() ?: 0
                        if (unread > 0) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(cs.primary)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (unread > 99) "99+" else unread.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onPrimary
                                )
                            }
                        }
                    }
                    Text(
                        text = chatSummary?.lastMessage?.takeIf { it.isNotBlank() } ?: shortId,
                        style = if (chatSummary != null) {
                            MaterialTheme.typography.bodySmall
                        } else {
                            MaterialTheme.typography.labelSmall
                        },
                        fontFamily = if (chatSummary != null) FontFamily.Default else FontFamily.Monospace,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(badgeColor.copy(alpha = 0.16f))
                        .clickable(onClick = onOpenSafetyNumber)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor
                    )
                }
            }

            // Bottom action bar: Chat, Voice, Video, and Verify controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ContactActionChip(
                    icon = Icons.AutoMirrored.Filled.Chat,
                    label = "Chat",
                    tint = cs.primary,
                    onClick = onOpenChat,
                    modifier = Modifier.weight(1f)
                )
                ContactActionChip(
                    icon = Icons.Default.Call,
                    label = "Voice",
                    tint = cs.primary,
                    onClick = onVoiceCall,
                    modifier = Modifier.weight(1f)
                )
                ContactActionChip(
                    icon = Icons.Default.Videocam,
                    label = "Video",
                    tint = cs.secondary,
                    onClick = onVideoCall,
                    modifier = Modifier.weight(1f)
                )
                ContactActionChip(
                    icon = Icons.Default.VerifiedUser,
                    label = "Verify",
                    tint = badgeColor,
                    onClick = onOpenSafetyNumber,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ContactActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .kybercallGlass(shape = RoundedCornerShape(12.dp), elevated = true)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.size(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun EmptyContactsCard(
    onOpenPairing: () -> Unit,
    onOpenLoopbackTest: () -> Unit,
) {
    KybercallGlassCard(
        shape = RoundedCornerShape(20.dp),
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
    val cs = MaterialTheme.colorScheme
    val timeLabel = remember(entry.startedAtMs) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(entry.startedAtMs))
    }
    KybercallGlassCard(shape = RoundedCornerShape(16.dp)) {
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
                tint = if (entry.outgoing) cs.secondary else cs.primary
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(alias, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${if (entry.withVideo) "Video" else "Voice"} · ${entry.durationSecs}s · $timeLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant
                )
            }
            Text(
                text = entry.outcome,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant
            )
        }
    }
}
