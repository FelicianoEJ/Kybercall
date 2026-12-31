package net.felicianoej.kybercall.ui.security

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import net.felicianoej.kybercall.security.KybercallSecurityConfig
import net.felicianoej.kybercall.ui.theme.LocalKybercallGlassStyle
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard

/**
 * Helper utilities for AndroidX [BiometricPrompt] supporting Fingerprint, Face Unlock, and
 * Device Credential (PIN/Pattern/Password) fallback safely across API 26–36.
 */
object KybercallBiometricAuth {

    fun allowedAuthenticators(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }
    }

    fun isAvailable(context: Context): Boolean {
        val mgr = BiometricManager.from(context)
        return mgr.canAuthenticate(allowedAuthenticators()) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onFailedAttempt: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }

            override fun onAuthenticationFailed() {
                onFailedAttempt()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                ) {
                    onError("Unlock canceled. Tap Unlock Vault to try again.")
                } else {
                    onError(errString.toString())
                }
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(allowedAuthenticators())
            .build()
        prompt.authenticate(promptInfo)
    }
}

/**
 * Full-screen privacy shield rendered above the entire navigation stack whenever Biometric App Lock
 * is engaged so no chats, contacts, or safety numbers are ever exposed until authenticated.
 */
@Composable
fun BiometricLockOverlay(
    securityConfig: KybercallSecurityConfig,
    onUnlocked: () -> Unit,
    onFailedAttempt: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val cs = MaterialTheme.colorScheme
    val glass = LocalKybercallGlassStyle.current
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun triggerPrompt() {
        val host = activity
        if (host == null) {
            errorMessage = "Biometric prompt unavailable in current host."
            return
        }
        errorMessage = null
        KybercallBiometricAuth.authenticate(
            activity = host,
            title = "Unlock Kybercall",
            subtitle = "Authenticate to access your encrypted Signal vault",
            onSuccess = onUnlocked,
            onFailedAttempt = {
                errorMessage = "Authentication failed. Try again."
                onFailedAttempt()
            },
            onError = { msg -> errorMessage = msg },
        )
    }

    LaunchedEffect(Unit) {
        triggerPrompt()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (glass.isPitchBlackOled) Color.Black else cs.background),
        contentAlignment = Alignment.Center
    ) {
        KybercallGlassCard(
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(cs.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Text(
                    text = "Kybercall Vault Locked",
                    style = MaterialTheme.typography.headlineSmall,
                    color = cs.onSurface,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Use your fingerprint, face, or device PIN to unlock encrypted chats and keys.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                if (securityConfig.maxFailedUnlocksBeforeWipe > 0 && securityConfig.failedUnlockCount > 0) {
                    val remaining = (securityConfig.maxFailedUnlocksBeforeWipe - securityConfig.failedUnlockCount)
                        .coerceAtLeast(0)
                    Text(
                        text = "Self-destruct armed: $remaining attempt(s) remaining before full wipe.",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (remaining <= 2) KybercallCrimson else KybercallAmber,
                        textAlign = TextAlign.Center
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelMedium,
                        color = KybercallCrimson,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Button(
                    onClick = { triggerPrompt() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null)
                    Text("  Unlock Vault")
                }
            }
        }
    }
}
