package com.nitesh.auficlone.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.support.v4.media.session.MediaSessionCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.nitesh.auficlone.MainActivity

object MediaActions {
    const val ACTION_PLAY_PAUSE = "com.nitesh.auficlone.ACTION_PLAY_PAUSE"
    const val ACTION_PREV = "com.nitesh.auficlone.ACTION_PREV"
    const val ACTION_NEXT = "com.nitesh.auficlone.ACTION_NEXT"
    const val CHANNEL_ID = "aufi_playback_channel"
    const val NOTIF_ID = 1001
}

class MediaNotificationHelper(
    private val context: Context,
    private val onPlayPause: () -> Unit,
    private val onPrev: () -> Unit,
    private val onNext: () -> Unit
) {
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val mediaSession = MediaSessionCompat(context, "AufiCloneSession").apply {
        isActive = true
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                MediaActions.ACTION_PLAY_PAUSE -> onPlayPause()
                MediaActions.ACTION_PREV -> onPrev()
                MediaActions.ACTION_NEXT -> onNext()
            }
        }
    }

    init {
        val channel = NotificationChannel(
            MediaActions.CHANNEL_ID,
            "Audio Playback",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val filter = IntentFilter().apply {
            addAction(MediaActions.ACTION_PLAY_PAUSE)
            addAction(MediaActions.ACTION_PREV)
            addAction(MediaActions.ACTION_NEXT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    fun updateNotification(title: String, subtitle: String, isPlaying: Boolean) {
        val openIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevPending = pendingAction(MediaActions.ACTION_PREV, 1)
        val playPending = pendingAction(MediaActions.ACTION_PLAY_PAUSE, 2)
        val nextPending = pendingAction(MediaActions.ACTION_NEXT, 3)

        val playIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playLabel = if (isPlaying) "Pause" else "Play"

        val notif = NotificationCompat.Builder(context, MediaActions.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Prev", prevPending)
            .addAction(playIcon, playLabel, playPending)
            .addAction(android.R.drawable.ic_media_next, "Next", nextPending)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()

        try {
            manager.notify(MediaActions.NOTIF_ID, notif)
        } catch (_: SecurityException) {
            // Notification permission not granted on Android 13+
        }
    }

    private fun pendingAction(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context, reqCode, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun release() {
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {}
        manager.cancel(MediaActions.NOTIF_ID)
        mediaSession.release()
    }
}
