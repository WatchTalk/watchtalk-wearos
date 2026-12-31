package com.watchtalk.wear.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.watchtalk.wear.MainActivity
import com.watchtalk.wear.R
import com.watchtalk.wear.WatchTalkApplication
import com.watchtalk.wear.protocol.ServerMessage
import com.watchtalk.wear.session.SessionController

/**
 * Keeps the microphone, CPU, and low-latency Wi-Fi radio awake while a WatchTalk call
 * is active, and surfaces an ongoing call notification + Wear OS OngoingActivity chip
 * with Mute, Hang Up, and optional 1-tap Approve (voice-approvable only) controls.
 */
class CallForegroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_MUTE -> {
                (application as? WatchTalkApplication)?.container?.session?.toggleMute()
                return START_NOT_STICKY
            }
            ACTION_APPROVE_HEAD -> {
                val approvalId = intent.getStringExtra(EXTRA_APPROVAL_ID)?.takeIf { it.isNotBlank() }
                if (approvalId != null) {
                    (application as? WatchTalkApplication)?.container?.session
                        ?.decideApproval(approvalId, approved = true)
                }
                return START_NOT_STICKY
            }
            ACTION_END_CALL -> {
                lastSyncedState = null
                (application as? WatchTalkApplication)?.container?.session?.end()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                lastSyncedState = null
                releaseLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val statusText = intent?.getStringExtra(EXTRA_STATUS) ?: "Voice call active"
        val isMuted = intent?.getBooleanExtra(EXTRA_MUTED, false) ?: false
        val approvalId = intent?.getStringExtra(EXTRA_APPROVAL_ID)?.takeIf { it.isNotBlank() }
        val approvalTitle = intent?.getStringExtra(EXTRA_APPROVAL_TITLE)?.takeIf { it.isNotBlank() }
        val approvalVoiceOk = intent?.getBooleanExtra(EXTRA_APPROVAL_VOICE_OK, false) ?: false

        acquireLocksIfNeeded()
        val notification = buildNotification(
            statusText = statusText,
            isMuted = isMuted,
            approvalId = approvalId,
            approvalTitle = approvalTitle,
            approvalVoiceOk = approvalVoiceOk,
        )
        try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (_: Exception) {}
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        lastSyncedState = null
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocksIfNeeded() {
        if (wakeLock == null) {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchTalk:ActiveCall")?.apply {
                setReferenceCounted(false)
                acquire(10 * 60 * 1000L)
            }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(lockMode, "WatchTalk:LowLatencyWifi")?.apply {
                setReferenceCounted(false)
                try {
                    acquire()
                } catch (_: Exception) {}
            }
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null

        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {}
        wifiLock = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_call),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "WatchTalk active voice conversation"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(
        statusText: String,
        isMuted: Boolean,
        approvalId: String? = null,
        approvalTitle: String? = null,
        approvalVoiceOk: Boolean = false,
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val muteIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CallForegroundService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val endIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, CallForegroundService::class.java).setAction(ACTION_END_CALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = when {
            !approvalTitle.isNullOrBlank() && approvalVoiceOk -> "Approve: $approvalTitle"
            !approvalTitle.isNullOrBlank() -> "Phone passkey tap needed"
            isMuted -> "$statusText · Muted"
            else -> statusText
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_watchtalk)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, if (isMuted) "Unmute" else "Mute", muteIntent)
            .addAction(0, "End", endIntent)

        // Never expose an Approve action for NEVER_VOICE_KINDS.
        if (approvalId != null && approvalVoiceOk) {
            val approveIntent = PendingIntent.getService(
                this,
                3,
                Intent(this, CallForegroundService::class.java)
                    .setAction(ACTION_APPROVE_HEAD)
                    .putExtra(EXTRA_APPROVAL_ID, approvalId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "Approve", approveIntent)
        }

        val ongoingLabel = when {
            !approvalTitle.isNullOrBlank() && approvalVoiceOk -> "Approve: $approvalTitle"
            !approvalTitle.isNullOrBlank() -> "Phone tap needed"
            isMuted -> "$statusText · Muted"
            else -> statusText
        }
        runCatching {
            val ongoingStatus = Status.Builder()
                .addTemplate("#status#")
                .addPart("status", Status.TextPart(ongoingLabel))
                .build()
            OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_watchtalk)
                .setTouchIntent(openAppIntent)
                .setStatus(ongoingStatus)
                .build()
                .apply(applicationContext)
        }

        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "watchtalk_active_call"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_TOGGLE_MUTE = "com.watchtalk.wear.action.TOGGLE_MUTE"
        const val ACTION_APPROVE_HEAD = "com.watchtalk.wear.action.APPROVE_HEAD"
        const val ACTION_END_CALL = "com.watchtalk.wear.action.END_CALL"
        const val ACTION_STOP = "com.watchtalk.wear.action.STOP"
        const val EXTRA_STATUS = "status"
        const val EXTRA_MUTED = "muted"
        const val EXTRA_APPROVAL_ID = "approval_id"
        const val EXTRA_APPROVAL_TITLE = "approval_title"
        const val EXTRA_APPROVAL_VOICE_OK = "approval_voice_ok"

        private data class SyncedNotificationState(
            val statusText: String,
            val isMuted: Boolean,
            val approvalId: String?,
            val approvalTitle: String?,
            val approvalVoiceOk: Boolean,
        )

        @Volatile
        private var lastSyncedState: SyncedNotificationState? = null

        fun syncWithPhase(
            context: Context,
            phase: SessionController.Phase,
            isMuted: Boolean,
            stagedApproval: ServerMessage.ApprovalStaged? = null,
        ) {
            val appCtx = context.applicationContext
            val statusText = when (phase) {
                SessionController.Phase.Starting -> "Starting…"
                SessionController.Phase.Connecting -> "Connecting…"
                is SessionController.Phase.Active -> when (phase.activity) {
                    SessionController.Activity.LISTENING,
                    SessionController.Activity.AGENT_SPEAKING -> "Voice call active"
                    SessionController.Activity.RECONNECTING -> "Reconnecting…"
                }
                SessionController.Phase.Idle,
                SessionController.Phase.Ending,
                is SessionController.Phase.Failed -> null
            }

            try {
                if (statusText != null) {
                    val nextState = SyncedNotificationState(
                        statusText = statusText,
                        isMuted = isMuted,
                        approvalId = stagedApproval?.approvalId,
                        approvalTitle = stagedApproval?.title,
                        approvalVoiceOk = stagedApproval?.voiceApprovable ?: false,
                    )
                    if (nextState == lastSyncedState) return
                    lastSyncedState = nextState

                    val intent = Intent(appCtx, CallForegroundService::class.java)
                        .putExtra(EXTRA_STATUS, statusText)
                        .putExtra(EXTRA_MUTED, isMuted)
                    if (stagedApproval != null) {
                        intent.putExtra(EXTRA_APPROVAL_ID, stagedApproval.approvalId)
                        intent.putExtra(EXTRA_APPROVAL_TITLE, stagedApproval.title)
                        intent.putExtra(EXTRA_APPROVAL_VOICE_OK, stagedApproval.voiceApprovable)
                    }
                    appCtx.startForegroundService(intent)
                } else {
                    if (lastSyncedState == null) return
                    lastSyncedState = null
                    appCtx.stopService(Intent(appCtx, CallForegroundService::class.java))
                }
            } catch (_: Exception) {}
        }
    }
}
