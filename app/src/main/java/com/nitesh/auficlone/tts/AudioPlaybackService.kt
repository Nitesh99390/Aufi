package com.nitesh.auficlone.tts

import android.app.Notification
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
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.nitesh.auficlone.MainActivity

class AudioPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "nx_aufi_playback_channel"
        const val NOTIF_ID = 5501

        const val ACTION_UPDATE = "com.nitesh.auficlone.ACTION_UPDATE"
        const val ACTION_TOGGLE = "com.nitesh.auficlone.ACTION_TOGGLE"
        const val ACTION_PREV = "com.nitesh.auficlone.ACTION_PREV"
        const val ACTION_NEXT = "com.nitesh.auficlone.ACTION_NEXT"
        const val ACTION_STOP = "com.nitesh.auficlone.ACTION_STOP"

        const val EXTRA_TITLE = "title"
        const val EXTRA_SUBTITLE = "subtitle"
        const val EXTRA_PLAYING = "playing"

        @Volatile
        var activeManager: TtsManager? = null

        fun updateNotification(context: Context, title: String, subtitle: String, isPlaying: Boolean) {
            val intent = Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_PLAYING, isPlaying)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {}
        }

        fun stopService(context: Context) {
            try {
                context.startService(
                    Intent(context, AudioPlaybackService::class.java).apply {
                        action = ACTION_STOP
                    }
                )
            } catch (_: Throwable) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                val mgr = activeManager
                if (mgr != null) {
                    if (mgr.isPlaying.value) mgr.pause() else mgr.play()
                }
            }
            ACTION_PREV -> activeManager?.skipPrevious()
            ACTION_NEXT -> activeManager?.skipNext()
            ACTION_STOP -> {
                activeManager?.pause(updateNotification = false)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "ANE"
                val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE) ?: "Listening..."
                val playing = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
                val notif = buildNotification(title, subtitle, playing)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceCompat.startForeground(
                            this,
                            NOTIF_ID,
                            notif,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        )
                    } else {
                        startForeground(NOTIF_ID, notif)
                    }
                } catch (_: Throwable) {}
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Audiobook Playback",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Lock-screen & background audiobook controls"
                    setShowBadge(false)
                }
                nm?.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(title: String, subtitle: String, isPlaying: Boolean): Notification {
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(this, 10, openIntent, piFlags)

        fun actionPi(action: String, req: Int): PendingIntent =
            PendingIntent.getService(
                this,
                req,
                Intent(this, AudioPlaybackService::class.java).apply { this.action = action },
                piFlags
            )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openPi)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Prev", actionPi(ACTION_PREV, 11))
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pause" else "Play",
                actionPi(ACTION_TOGGLE, 12)
            )
            .addAction(android.R.drawable.ic_media_next, "Next", actionPi(ACTION_NEXT, 13))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", actionPi(ACTION_STOP, 14))
            .setStyle(MediaStyle().setShowActionsInCompactView(0, 1, 2))
            .build()
    }
}
