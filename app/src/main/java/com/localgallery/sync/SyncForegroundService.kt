package com.localgallery.sync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.localgallery.LocalGalleryApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs while a sync does. It owns nothing: the sync itself runs in [SyncController]. The service shows the progress
 * notification and holds the CPU and Wi-Fi awake, so locking the phone does not freeze the transfer.
 * It stops itself as soon as the sync is no longer running.
 */
class SyncForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(
            SyncNotifications.ID,
            SyncNotifications.build(this, "Syncing photos", null),
            SyncNotifications.FOREGROUND_TYPE,
        )
        acquireLocks()
        if (job == null) {
            val controller = (application as LocalGalleryApp).container.syncController
            job = scope.launch {
                controller.state.collect { state ->
                    when (state) {
                        SyncState.Checking -> {
                            getSystemService(android.app.NotificationManager::class.java).cancel(SyncNotifications.ALERT_ID)
                            notify("Syncing photos", null)
                        }
                        is SyncState.Syncing -> notify("Syncing photos", state.done to state.total, state.progress)
                        is SyncState.NasFull -> {
                            notifyNasFull(state.remaining)
                            stopSelf()
                        }
                        else -> stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission") // the system drops it if notifications are not allowed
    private fun notifyNasFull(remaining: Int) {
        getSystemService(android.app.NotificationManager::class.java)
            .notify(SyncNotifications.ALERT_ID, SyncNotifications.buildNasFull(this, remaining))
    }

    private fun notify(title: String, progress: Pair<Int, Int>?, text: String? = null) {
        getSystemService(android.app.NotificationManager::class.java)
            .notify(SyncNotifications.ID, SyncNotifications.build(this, title, progress, text))
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SyncingGallery:sync")
                .apply { acquire(MAX_HOLD_MS) }
        }
        if (wifiLock == null) {
            wifiLock = getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "SyncingGallery:sync")
                .apply { acquire() }
        }
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        /** Safety net so a bug can never hold the CPU awake forever. */
        private const val MAX_HOLD_MS = 2 * 60 * 60 * 1000L

        /** Starts the service. Android only allows this while the app is visible; otherwise the sync just runs unprotected. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, SyncForegroundService::class.java))
            } catch (e: Exception) {
                // Not allowed from the background; the sync still runs, and the worker covers an interruption.
            }
        }
    }
}
