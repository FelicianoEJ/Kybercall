package net.felicianoej.kybercall.ui.security

import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import net.felicianoej.kybercall.security.KybercallSecurityConfig
import net.felicianoej.kybercall.security.SecurityPolicyEvaluator
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors

/**
 * Security, Biometrics & Self-Destruct Configuration Screen.
 *
 * Allows enabling fingerprint/face/PIN vault lock, configuring auto-lock timeout,
 * blocking screenshots (`FLAG_SECURE`), arming automated self-destruct triggers
 * (failed-unlock threshold & inactivity dead-man timer), and executing an immediate
 * forensic self-destruct wipe of all keys, identity, chats, attachments, and logs.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SecuritySettingsScreen(
    config: KybercallSecurityConfig,
    strongBoxSupported: Boolean,
    isWiping: Boolean,
    onUpdateConfig: ((KybercallSecurityConfig) -> KybercallSecurityConfig) -> Unit,
    onLockNow: () -> Unit,
    onExecuteSelfDestruct: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val cs = MaterialTheme.colorScheme
    val biometricReady = remember { KybercallBiometricAuth.isAvailable(context) }

    var showWipeDialog by remember { mutableStateOf(false) }
    var wipeConfirmInput by remember { mutableStateOf("") }

    fun toggleBiometricLock(desired: Boolean) {
        if (desired && !biometricReady) {
            Toast.makeText(
                context,
                "Enroll a fingerprint, face unlock, or screen lock PIN in Android Settings first.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val host = activity
        if (host == null) {
            onUpdateConfig { it.copy(biometricLockEnabled = desired) }
            return
        }
        KybercallBiometricAuth.authenticate(
            activity = host,
            title = if (desired) "Enable Vault Lock" else "Disable Vault Lock",
            subtitle = if (desired) {
                "Verify your identity to protect Kybercall with biometrics"
            } else {
                "Verify your identity before disabling vault lock"
            },
            onSuccess = {
                onUpdateConfig {
                    it.copy(
                        biometricLockEnabled = desired,
                        failedUnlockCount = 0,
                        lastUnlockedAtMs = System.currentTimeMillis(),
                    )
                }
            },
            onFailedAttempt = { },
            onError = { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        )
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = cs.onBackground,
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = { Text("Security & Self-Destruct") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isWiping) {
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
            // 1. Biometric & Device Credential Lock
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Fingerprint, contentDescription = null, tint = cs.primary)
                        Text(
                            "Biometric Vault Lock",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.primary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Require Biometrics / Device PIN", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (biometricReady) {
                                    "Uses Android BiometricPrompt (fingerprint, face, or device PIN fallback)."
                                } else {
                                    "No screen lock or biometric enrolled in Android system settings."
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (biometricReady) cs.onSurfaceVariant else KybercallAmber
                            )
                        }
                        Switch(
                            checked = config.biometricLockEnabled,
                            onCheckedChange = { toggleBiometricLock(it) }
                        )
                    }

                    if (config.biometricLockEnabled) {
                        Text(
                            text = "Auto-Lock After Leaving App",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurface
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            KybercallSecurityConfig.AUTO_LOCK_PRESETS_SECONDS.forEach { secs ->
                                FilterChip(
                                    selected = config.autoLockTimeoutSeconds == secs,
                                    onClick = {
                                        onUpdateConfig { it.copy(autoLockTimeoutSeconds = secs) }
                                    },
                                    label = { Text(SecurityPolicyEvaluator.formatAutoLockLabel(secs)) }
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onLockNow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null)
                            Text("  Lock Vault Now")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Block Screenshots & Recents Preview", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Enables Android FLAG_SECURE so screen capture and app-switcher thumbnails stay blank.",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = config.blockScreenshots,
                            onCheckedChange = { enabled ->
                                onUpdateConfig { it.copy(blockScreenshots = enabled) }
                            }
                        )
                    }
                }
            }

            // 2. Automated Self-Destruct Safeguards
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = KybercallAmber)
                        Text(
                            "Automated Self-Destruct Triggers",
                            style = MaterialTheme.typography.titleMedium,
                            color = KybercallAmber
                        )
                    }

                    Text(
                        text = "Wipe After Failed Biometric Unlocks",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurface
                    )
                    Text(
                        text = "Automatically destroys all cryptographic keys and data after consecutive failed unlock attempts.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KybercallSecurityConfig.FAILED_WIPE_PRESETS.forEach { limit ->
                            FilterChip(
                                selected = config.maxFailedUnlocksBeforeWipe == limit,
                                onClick = {
                                    onUpdateConfig {
                                        it.copy(
                                            maxFailedUnlocksBeforeWipe = limit,
                                            failedUnlockCount = 0,
                                        )
                                    }
                                },
                                label = { Text(if (limit == 0) "Off" else "$limit tries") }
                            )
                        }
                    }

                    Text(
                        text = "Inactivity Dead-Man Switch",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurface
                    )
                    Text(
                        text = "If Kybercall is not opened or unlocked within this window, the vault automatically self-destructs on next launch.",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KybercallSecurityConfig.INACTIVITY_WIPE_PRESETS_DAYS.forEach { days ->
                            FilterChip(
                                selected = config.inactivityWipeDays == days,
                                onClick = {
                                    onUpdateConfig {
                                        it.copy(
                                            inactivityWipeDays = days,
                                            lastUnlockedAtMs = System.currentTimeMillis(),
                                        )
                                    }
                                },
                                label = { Text(if (days == 0) "Off" else "$days days") }
                            )
                        }
                    }
                }
            }

            // 3. Hardware Key Custody Summary & Manual Panic Self-Destruct
            KybercallGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.5.dp, KybercallCrimson.copy(alpha = 0.72f), RoundedCornerShape(18.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = KybercallCrimson)
                        Text(
                            "Self-Destruct — Complete Wipe",
                            style = MaterialTheme.typography.titleMedium,
                            color = KybercallCrimson
                        )
                    }

                    Text(
                        text = "Permanently destroys every secret and artifact stored by Kybercall on this device:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface
                    )
                    Text(
                        text = "• Deletes the hardware AES-256-GCM master KEK from Android Keystore (${
                            if (strongBoxSupported) "StrongBox" else "Hardware TEE"
                        })\n" +
                            "• Random-overwrites, zero-fills, and unlinks the encrypted SQLCipher vault, WAL & SHM files\n" +
                            "• Erases your Signal PQXDH identity, Kyber1024 prekeys, Double Ratchet sessions, and Iroh keypair\n" +
                            "• Wipes all contacts, 1:1 chats, group chats, voice notes, photos, attachments, call logs, custom relays, wallpapers, and developer logs\n" +
                            "• Resets Kybercall to a brand-new blank identity (contacts will need to re-pair)",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant
                    )

                    if (isWiping) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(color = KybercallCrimson)
                            Text(
                                "Shredding vault & destroying hardware keys…",
                                color = KybercallCrimson,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    } else {
                        Button(
                            onClick = {
                                wipeConfirmInput = ""
                                showWipeDialog = true
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = KybercallCrimson,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.DeleteForever, contentDescription = null)
                            Text("  Self-Destruct Everything Now")
                        }
                    }
                }
            }
        }
    }

    if (showWipeDialog) {
        AlertDialog(
            onDismissRequest = { showWipeDialog = false },
            icon = {
                Icon(Icons.Default.Warning, contentDescription = null, tint = KybercallCrimson)
            },
            title = { Text("Irreversible Self-Destruct Wipe") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "This permanently destroys your Signal identity, hardware Android Keystore KEK, all encrypted messages, groups, voice notes, contacts, and network profiles. There is NO cloud backup or undo.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Type WIPE below to confirm:",
                        style = MaterialTheme.typography.labelLarge,
                        color = KybercallCrimson
                    )
                    OutlinedTextField(
                        value = wipeConfirmInput,
                        onValueChange = { wipeConfirmInput = it },
                        singleLine = true,
                        placeholder = { Text("WIPE", fontFamily = FontFamily.Monospace) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = wipeConfirmInput == "WIPE",
                    colors = ButtonDefaults.buttonColors(
                        containerColor = KybercallCrimson,
                        contentColor = Color.White,
                    ),
                    onClick = {
                        showWipeDialog = false
                        onExecuteSelfDestruct()
                    }
                ) {
                    Text("Destroy All Data & Keys")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWipeDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
