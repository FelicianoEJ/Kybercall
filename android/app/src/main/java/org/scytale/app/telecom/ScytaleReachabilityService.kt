package org.scytale.app.telecom

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.scytale.app.MainActivity
import org.scytale.app.R

/**
 * Opt-in Always-Reachable Mode foreground service (`specialUse`).
 *
 * Keeps the local Iroh QUIC socket and user-configured decentralized signaling relay
 * subscriptions alive in the background without relying on Google FCM or centralized push servers.
 * Users can toggle or pause this mode anytime from Settings or directly from the notification.
 */
class ScytaleReachabilityService : Service() {

    companion object {
        private const val CHANNEL_ID = "scytale_reachability_channel"
        private const val NOTIFICATION_ID = 4102
        const val ACTION_START = "org.scytale.app.action.REACHABILITY_START"
        const val ACTION_STOP = "org.scytale.app.action.REACHABILITY_STOP"

        fun start(context: Context, profileLabel: String) {
            val intent = Intent(context, ScytaleReachabilityService::class.java).apply {
                action = ACTION_START
                putExtra("profile_label", profileLabel)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScytaleReachabilityService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val profileLabel = intent?.getStringExtra("profile_label") ?: "Zero-Server (LAN & Direct)"
        ensureChannel()

        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, ScytaleReachabilityService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_scytale_launcher)
            .setContentTitle("Scytale P2P Listener Active")
            .setContentText("Profile: $profileLabel · Zero centralized push")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, "Pause", pauseIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun ensureChannel() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "P2P Background Reachability",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Scytale reachable for serverless peer-to-peer calls and messages without FCM."
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }
}
