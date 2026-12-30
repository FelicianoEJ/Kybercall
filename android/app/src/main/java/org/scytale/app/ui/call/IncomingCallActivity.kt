package org.scytale.app.ui.call

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.scytale.app.MainActivity
import org.scytale.app.ScytaleApp
import org.scytale.app.telecom.ScytaleCallService
import org.scytale.app.ui.theme.ScytaleCrimson
import org.scytale.app.ui.theme.ScytaleEmerald
import org.scytale.app.ui.theme.ScytaleObsidian
import org.scytale.app.ui.theme.ScytaleTheme

/**
 * Full-screen lock-screen Activity shown for incoming Signal-authenticated P2P calls.
 */
class IncomingCallActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        val callId = intent.getStringExtra(ScytaleCallService.EXTRA_CALL_ID).orEmpty()
        val peerAlias = intent.getStringExtra(ScytaleCallService.EXTRA_PEER_ALIAS) ?: "Encrypted Peer"
        val withVideo = intent.getBooleanExtra(ScytaleCallService.EXTRA_WITH_VIDEO, false)
        val repo = (application as ScytaleApp).repository

        setContent {
            ScytaleTheme {
                IncomingCallUi(
                    peerAlias = peerAlias,
                    withVideo = withVideo,
                    onDecline = {
                        repo.declineIncomingCall(callId)
                        finish()
                    },
                    onAccept = {
                        repo.acceptIncomingCall(callId, withVideo)
                        startActivity(
                            Intent(this, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                        )
                        finish()
                    }
                )
            }
        }
    }
}

@Composable
private fun IncomingCallUi(
    peerAlias: String,
    withVideo: Boolean,
    onDecline: () -> Unit,
    onAccept: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ScytaleObsidian)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(top = 48.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = ScytaleEmerald, modifier = Modifier.size(16.dp))
                Text(
                    text = if (withVideo) "Incoming E2EE Video Call" else "Incoming E2EE Voice Call",
                    style = MaterialTheme.typography.labelMedium,
                    color = ScytaleEmerald
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            Box(
                modifier = Modifier
                    .size(108.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = peerAlias.take(1).uppercase(),
                    style = MaterialTheme.typography.headlineLarge,
                    color = ScytaleEmerald
                )
            }
            Text(peerAlias, style = MaterialTheme.typography.headlineLarge, color = Color.White)
            Text(
                text = "Signal Protocol PQXDH Authenticated",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(64.dp),
            modifier = Modifier.padding(bottom = 36.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(
                    onClick = onDecline,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(ScytaleCrimson)
                ) {
                    Icon(Icons.Default.CallEnd, contentDescription = "Decline", tint = Color.White, modifier = Modifier.size(34.dp))
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Decline", color = Color.White)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(
                    onClick = onAccept,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(ScytaleEmerald)
                ) {
                    Icon(
                        imageVector = if (withVideo) Icons.Default.Videocam else Icons.Default.Call,
                        contentDescription = "Accept",
                        tint = Color.Black,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Answer", color = Color.White)
            }
        }
    }
}
