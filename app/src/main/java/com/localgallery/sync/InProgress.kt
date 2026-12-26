package com.localgallery.sync

/**
 * Which files are being worked on, to label the progress. Several upload at once, and it is a video that explains a
 * wait, so "video" wins while any is still going. Not thread-safe: the caller locks.
 */
class InProgress {
    private var videos = 0
    private var images = 0
    private var lastWasVideo = false

    fun start(video: Boolean) {
        if (video) videos++ else images++
    }

    fun finish(video: Boolean) {
        if (video) videos-- else images--
        lastWasVideo = video
    }

    /** True for a video, false for images only. Between files, it is whatever finished last. */
    val video: Boolean get() = videos > 0 || (images == 0 && lastWasVideo)
}
