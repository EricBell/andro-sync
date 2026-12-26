package com.localgallery.ui.compare

import android.media.MediaPlayer
import android.net.Uri
import android.text.format.Formatter
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import com.localgallery.ui.details.DetailsSheet
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.gallery.formatDuration
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

/** How many items can be compared at once. */
val COMPARE_COUNT = 2..4

/**
 * Two to four items at once: two side by side (or stacked in portrait), three or four in a 2x2 grid. Photos zoom
 * and pan together unless unlinked; videos play muted when tapped.
 */
@Composable
fun CompareScreen(
    items: List<MediaItem>,
    onClose: () -> Unit,
    onDelete: (MediaItem) -> Unit,
    loadMetadata: suspend (MediaItem) -> MediaMetadata?,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)
    var linked by rememberSaveable { mutableStateOf(true) }
    var zooms by remember { mutableStateOf(mapOf<String, Zoom>()) }
    var lastTouched by remember { mutableStateOf<String?>(null) }
    var detailsFor by remember { mutableStateOf<MediaItem?>(null) }
    val keys = items.map { it.contentHash }

    val pane: @Composable (MediaItem, Modifier) -> Unit = { item, paneModifier ->
        key(item.contentHash) {
            Pane(
                item = item,
                zoom = zooms[item.contentHash] ?: Zoom(),
                onZoom = {
                    lastTouched = item.contentHash
                    zooms = applyZoom(zooms, keys, item.contentHash, it, linked)
                },
                onDetails = { detailsFor = item },
                onDelete = { onDelete(item) },
                modifier = paneModifier,
            )
        }
    }

    Column(modifier.fillMaxSize().background(Color.Black).blockTouches().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("Compare", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 4.dp))
            TextButton(
                onClick = {
                    linked = !linked
                    // Linking again brings every pane to where the last touched one is.
                    if (linked) zooms = lastTouched?.let { zooms[it] }?.let { z -> keys.associateWith { z } } ?: emptyMap()
                },
            ) { Text(if (linked) "Zoom: linked" else "Zoom: separate") }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val gap = Arrangement.spacedBy(3.dp)
            when {
                items.size == 2 && maxWidth > maxHeight -> Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
                    items.forEach { pane(it, Modifier.weight(1f).fillMaxSize()) }
                }
                items.size == 2 -> Column(Modifier.fillMaxSize(), verticalArrangement = gap) {
                    items.forEach { pane(it, Modifier.weight(1f).fillMaxWidth()) }
                }
                else -> Column(Modifier.fillMaxSize(), verticalArrangement = gap) {
                    items.chunked(2).forEach { pair ->
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = gap) {
                            pair.forEach { pane(it, Modifier.weight(1f).fillMaxSize()) }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }

    detailsFor?.let { DetailsSheet(listOf(it), loadMetadata, onDismiss = { detailsFor = null }) }
}

@Composable
private fun Pane(
    item: MediaItem,
    zoom: Zoom,
    onZoom: (Zoom) -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    Box(modifier.clipToBounds()) {
        if (item.isVideo) VideoPane(item) else PhotoPane(item, zoom, onZoom)
        Text(
            listOfNotNull(
                item.displayName,
                Formatter.formatFileSize(context, item.sizeBytes),
                if (item.isVideo) formatDuration(item.durationMs) else null,
            ).joinToString(" · "),
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).background(GalleryColors.Pill).padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Row(Modifier.align(Alignment.BottomEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onDetails, modifier = Modifier.background(GalleryColors.Pill)) {
                Icon(GalleryIcons.Info, contentDescription = "Details of ${item.displayName}")
            }
            IconButton(onClick = onDelete, modifier = Modifier.background(GalleryColors.Pill)) {
                Icon(GalleryIcons.Delete, contentDescription = "Delete ${item.displayName}")
            }
        }
    }
}

@Composable
private fun PhotoPane(item: MediaItem, zoom: Zoom, onZoom: (Zoom) -> Unit) {
    val current by rememberUpdatedState(zoom)
    val change by rememberUpdatedState(onZoom)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { change(if (current.isZoomed) Zoom() else Zoom(scale = 2.5f)) })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // Kept here because recomposition may lag behind a fast gesture.
                    var value = current
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1 || value.isZoomed) {
                            val pan = event.calculatePan()
                            val next = value.gesture(event.calculateZoom(), pan.x, pan.y, size.width, size.height)
                            if (next != value) {
                                value = next
                                change(next)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.x
                translationY = zoom.y
            },
    ) {
        MediaImage(uri = item.uri, contentDescription = item.displayName, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}

/** A still frame until tapped, then the video, muted so several can run at once. Tap again to stop. */
@Composable
internal fun VideoPane(item: MediaItem) {
    var playing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (playing) {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        setOnPreparedListener { player: MediaPlayer ->
                            player.setVolume(0f, 0f)
                            player.isLooping = true
                            start()
                        }
                        setVideoURI(Uri.parse(item.uri))
                    }
                },
                onRelease = { it.stopPlayback() },
            )
        } else {
            MediaImage(uri = item.uri, contentDescription = item.displayName, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            Icon(GalleryIcons.Play, contentDescription = "Play", modifier = Modifier.size(56.dp), tint = Color.White)
        }
        // Above the platform view so taps reach Compose.
        Box(Modifier.fillMaxSize().clickable { playing = !playing })
    }
}

/** Keeps taps on empty parts of a full-screen overlay from reaching the gallery underneath. */
internal fun Modifier.blockTouches(): Modifier = pointerInput(Unit) { detectTapGestures { } }
