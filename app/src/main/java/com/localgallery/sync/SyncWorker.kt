package com.localgallery.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.localgallery.LocalGalleryApp
import java.util.concurrent.TimeUnit

/**
 * Lets a sync that was interrupted by the app going to the background finish on an unmetered network.
 * It runs the same [SyncController], so it can never overlap a sync the app is already doing.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val controller = (applicationContext as LocalGalleryApp).container.syncController
        // Keep running with a notification so Android does not stop us part-way through a large transfer.
        try {
            setForeground(getForegroundInfo())
        } catch (e: Exception) {
            // Android refuses this when started from the background without an exemption; run as plain work.
        }
        // If the app's own run is still going, wait for it, then do whatever it left unfinished.
        controller.awaitIdle()
        return when (controller.sync(automatic = false)) {
            SyncState.Offline, is SyncState.Paused -> Result.retry() // not on Wi-Fi / home yet; try again later
            is SyncState.Error, is SyncState.NasFull -> Result.failure() // retrying won't help until space is freed
            else -> Result.success()
        }
    }

    override suspend fun getForegroundInfo() =
        ForegroundInfo(SyncNotifications.ID, SyncNotifications.build(applicationContext, "Syncing photos", null), SyncNotifications.FOREGROUND_TYPE)

    companion object {
        private const val UNIQUE_NAME = "nas-sync"

        /** Drops the queued or running background sync. */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }

        /** Queues one background sync, only on an unmetered network. Does nothing if one is already queued. */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
