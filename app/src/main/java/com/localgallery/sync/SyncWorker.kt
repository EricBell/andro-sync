package com.localgallery.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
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
        return when (controller.sync(automatic = false)) {
            SyncState.Offline -> Result.retry() // not home yet; try again later
            is SyncState.Error -> Result.failure()
            else -> Result.success()
        }
    }

    companion object {
        private const val UNIQUE_NAME = "nas-sync"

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
