package com.localgallery.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.localgallery.LocalGalleryApp

/** The Stop button on the "Syncing photos" notification. */
class StopSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as LocalGalleryApp).container.syncController.stop()
    }
}
