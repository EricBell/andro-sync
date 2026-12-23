package com.localgallery

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.localgallery.di.AppContainer

class LocalGalleryApp : Application(), SingletonImageLoader.Factory {

    val container: AppContainer by lazy { AppContainer(this) }

    // WorkManager initializes itself with defaults; Milestone 3 adds the SyncWorker and any custom config.

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            // Lets Coil draw a frame for video thumbnails.
            .components { add(VideoFrameDecoder.Factory()) }
            .crossfade(true)
            .build()
}
