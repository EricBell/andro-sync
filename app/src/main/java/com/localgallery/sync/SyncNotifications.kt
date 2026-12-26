package com.localgallery.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import com.localgallery.MainActivity

/** The "Syncing photos" notification shown while a sync runs, which also keeps Android from stopping it. */
object SyncNotifications {
    const val ID = 4001
    const val ALERT_ID = 4002
    private const val CHANNEL = "sync"
    private const val ALERT_CHANNEL = "sync_alerts"

    val FOREGROUND_TYPE = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

    fun build(context: Context, title: String, progress: Pair<Int, Int>?, text: String? = null): Notification {
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                PendingIntent.getBroadcast(
                    context, 0, Intent(context, StopSyncReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        if (progress != null) {
            builder.setContentText(text ?: "${progress.first} of ${progress.second}")
            builder.setProgress(progress.second, progress.first, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    /** A dismissible heads-up that the NAS is full; unlike the progress notification it stays after the sync ends. */
    fun buildNasFull(context: Context, remaining: Int): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(ALERT_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL, "Sync problems", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Shown when syncing cannot continue, for example when the NAS is full"
                },
            )
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Your NAS is full")
            .setContentText("$remaining photo(s) are not backed up yet. Free up space on the NAS, then sync again.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Sync", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while photos are being copied to or from your NAS"
                },
            )
        }
    }
}
