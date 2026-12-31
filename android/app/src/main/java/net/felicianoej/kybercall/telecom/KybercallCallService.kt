package net.felicianoej.kybercall.telecom

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import net.felicianoej.kybercall.MainActivity
import net.felicianoej.kybercall.R
import net.felicianoej.kybercall.KybercallApp
import net.felicianoej.kybercall.ui.call.IncomingCallActivity

/**
 * Typed Foreground Service (`phoneCall|microphone|camera`) presenting Android 12+
 * [NotificationCompat.CallStyle] incoming and ongoing call notifications, holding a CPU
 * `PARTIAL_WAKE_LOCK` during active calls so QUIC/Opus/video pipelines never stall in Doze,
 * and wiring notification Answer/Decline/Hangup actions directly to Kybercall's hardened teardown path.
 */
class KybercallCallService : Service() {

    companion object {
        private const val CHANNEL_INCOMING = "kybercall_incoming_calls"
        private const val CHANNEL_ONGOING = "kybercall_ongoing_calls"
        private const val NOTIFICATION_ID = 4101
        private const val CALL_WAKELOCK_TAG = "Kybercall:ActiveCallCpu"
        private const val CALL_WAKELOCK_MAX_MS = 4L * 60L * 60L * 1_000L

        const val ACTION_INCOMING_CALL = "net.felicianoej.kybercall.action.CALL_INCOMING"
        const val ACTION_ONGOING_CALL = "net.felicianoej.kybercall.action.CALL_ONGOING"
        const val ACTION_ANSWER_CALL = "net.felicianoej.kybercall.action.CALL_ANSWER"
        const val ACTION_DECLINE_CALL = "net.felicianoej.kybercall.action.CALL_DECLINE"
        const val ACTION_HANGUP_CALL = "net.felicianoej.kybercall.action.CALL_HANGUP"
        const val ACTION_STOP_SERVICE = "net.felicianoej.kybercall.action.CALL_STOP"

        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_PEER_ALIAS = "extra_peer_alias"
        const val EXTRA_WITH_VIDEO = "extra_with_video"

        fun showIncomingCall(
            context: Context,
            callId: String,
            peerAlias: String,
            withVideo: Boolean,
        ) {
            val intent = Intent(context, KybercallCallService::class.java).apply {
                action = ACTION_INCOMING_CALL
                putExtra(EXTRA_CALL_ID, callId)
                putExtra(EXTRA_PEER_ALIAS, peerAlias)
                putExtra(EXTRA_WITH_VIDEO, withVideo)
            }
            startForegroundCompat(context, intent)
        }

        fun showOngoingCall(
            context: Context,
            callId: String,
            peerAlias: String,
            withVideo: Boolean,
        ) {
            val intent = Intent(context, KybercallCallService::class.java).apply {
                action = ACTION_ONGOING_CALL
                putExtra(EXTRA_CALL_ID, callId)
                putExtra(EXTRA_PEER_ALIAS, peerAlias)
                putExtra(EXTRA_WITH_VIDEO, withVideo)
            }
            startForegroundCompat(context, intent)
        }

        fun stopCallService(context: Context) {
            runCatching {
                context.stopService(Intent(context, KybercallCallService::class.java))
            }
        }

        private fun startForegroundCompat(context: Context, intent: Intent) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { err ->
                android.util.Log.w("KybercallCallSvc", "FGS start skipped: ${err.message}")
            }
        }
    }

    private var cpuWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseCpuWakeLock()
        super.onDestroy()
    }

    private fun acquireCpuWakeLock() {
        runCatching {
            val current = cpuWakeLock
            if (current != null && current.isHeld) return
            val pm = getSystemService(PowerManager::class.java) ?: return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, CALL_WAKELOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(CALL_WAKELOCK_MAX_MS)
            }
            cpuWakeLock = wl
        }
    }

    private fun releaseCpuWakeLock() {
        runCatching {
            cpuWakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
            cpuWakeLock = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val callId = intent.getStringExtra(EXTRA_CALL_ID).orEmpty()
        val peerAlias = intent.getStringExtra(EXTRA_PEER_ALIAS) ?: "Encrypted Peer"
        val withVideo = intent.getBooleanExtra(EXTRA_WITH_VIDEO, false)
        val app = applicationContext as? KybercallApp

        when (action) {
            ACTION_STOP_SERVICE -> {
                releaseCpuWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_DECLINE_CALL -> {
                releaseCpuWakeLock()
                app?.repository?.declineIncomingCall(callId)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_HANGUP_CALL -> {
                releaseCpuWakeLock()
                app?.repository?.hangupImmediate(callId)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_ANSWER_CALL -> {
                acquireCpuWakeLock()
                app?.repository?.acceptIncomingCall(callId, withVideo)
                postOngoingNotification(callId, peerAlias, withVideo)
                val openMain = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openMain)
            }

            ACTION_INCOMING_CALL -> {
                acquireCpuWakeLock()
                postIncomingNotification(callId, peerAlias, withVideo)
            }

            ACTION_ONGOING_CALL -> {
                acquireCpuWakeLock()
                postOngoingNotification(callId, peerAlias, withVideo)
            }
        }
        return START_NOT_STICKY
    }

    private fun postIncomingNotification(callId: String, peerAlias: String, withVideo: Boolean) {
        ensureChannels()
        val caller = Person.Builder()
            .setName(peerAlias)
            .setImportant(true)
            .build()

        val fullScreenIntent = PendingIntent.getActivity(
            this,
            200,
            Intent(this, IncomingCallActivity::class.java).apply {
                putExtra(EXTRA_CALL_ID, callId)
                putExtra(EXTRA_PEER_ALIAS, peerAlias)
                putExtra(EXTRA_WITH_VIDEO, withVideo)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val answerIntent = PendingIntent.getService(
            this,
            201,
            Intent(this, KybercallCallService::class.java).apply {
                action = ACTION_ANSWER_CALL
                putExtra(EXTRA_CALL_ID, callId)
                putExtra(EXTRA_PEER_ALIAS, peerAlias)
                putExtra(EXTRA_WITH_VIDEO, withVideo)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val declineIntent = PendingIntent.getService(
            this,
            202,
            Intent(this, KybercallCallService::class.java).apply {
                action = ACTION_DECLINE_CALL
                putExtra(EXTRA_CALL_ID, callId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_INCOMING)
            .setSmallIcon(R.drawable.ic_kybercall_notification)
            .setContentTitle(peerAlias)
            .setContentText(if (withVideo) "Incoming E2EE Video Call" else "Incoming E2EE Voice Call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setFullScreenIntent(fullScreenIntent, true)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(caller, declineIntent, answerIntent)
                    .setIsVideo(withVideo)
            )
            .build()

        startTypedForeground(notification, includeMic = false, includeCamera = false)
    }

    private fun postOngoingNotification(callId: String, peerAlias: String, withVideo: Boolean) {
        ensureChannels()
        val caller = Person.Builder()
            .setName(peerAlias)
            .setImportant(true)
            .build()

        val contentIntent = PendingIntent.getActivity(
            this,
            203,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val hangupIntent = PendingIntent.getService(
            this,
            204,
            Intent(this, KybercallCallService::class.java).apply {
                action = ACTION_HANGUP_CALL
                putExtra(EXTRA_CALL_ID, callId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_kybercall_notification)
            .setContentTitle(peerAlias)
            .setContentText("End-to-End Encrypted · PQXDH + SFrame")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setUsesChronometer(true)
            .setContentIntent(contentIntent)
            .setStyle(
                NotificationCompat.CallStyle.forOngoingCall(caller, hangupIntent)
                    .setIsVideo(withVideo)
            )
            .build()

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val hasCam = withVideo && ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        startTypedForeground(notification, includeMic = hasMic, includeCamera = hasCam)
    }

    private fun startTypedForeground(
        notification: android.app.Notification,
        includeMic: Boolean,
        includeCamera: Boolean,
    ) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                if (includeMic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (includeCamera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                try {
                    startForeground(NOTIFICATION_ID, notification, types)
                } catch (_: SecurityException) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                    )
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var types = 0
                if (includeMic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (includeCamera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (types != 0) {
                    startForeground(NOTIFICATION_ID, notification, types)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            android.util.Log.w("KybercallCallSvc", "startTypedForeground skipped: ${err.message}")
        }
    }

    private fun ensureChannels() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_INCOMING) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_INCOMING,
                    "Incoming Encrypted Calls",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts for incoming Signal-encrypted P2P voice and video calls."
                }
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_ONGOING) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ONGOING,
                    "Ongoing Encrypted Calls",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Controls and timer for active encrypted P2P calls."
                    setSound(null, null)
                }
            )
        }
    }
}
