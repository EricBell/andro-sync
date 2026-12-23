@file:OptIn(ExperimentalMaterial3Api::class)

package com.localgallery.ui.viewer

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.pager.PagerState
import android.media.MediaPlayer
import android.net.Uri
import android.widget.VideoView
import com.localgallery.data.MediaItem
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.gallery.formatDuration
import com.localgallery.ui.gallery.shareMedia
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val FilmstripHeight = 88.dp
private val ActionPillHeight = 78.dp

/**
 * Fullscreen viewer: swipe left/right through [items], pinch or double-tap to zoom photos, play videos,
 * jump around with the filmstrip. Tap toggles the controls.
 */
@Composable
fun ViewerScreen(
    items: List<MediaItem>,
    startIndex: Int,
    onClose: () -> Unit,
    onDelete: (MediaItem) -> Unit,
    onMove: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = startIndex.coerceIn(0, items.lastIndex)) { items.size }
    var controlsVisible by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var detailsFor by remember { mutableStateOf<MediaItem?>(null) }

    val current = items[pagerState.currentPage.coerceIn(0, items.lastIndex)]

    Box(modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !zoomed,
            key = { items[it.coerceIn(0, items.lastIndex)].contentHash },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            val isCurrent = pagerState.currentPage == page
            if (item.isVideo) {
                VideoPage(
                    item = item,
                    active = isCurrent,
                    controlsVisible = controlsVisible,
                    controlsBottomPadding = FilmstripHeight + ActionPillHeight + 40.dp,
                    onTap = { controlsVisible = !controlsVisible },
                )
            } else {
                ZoomableImage(
                    uri = item.uri,
                    contentDescription = item.displayName,
                    onTap = { controlsVisible = !controlsVisible },
                    onZoomChanged = { if (isCurrent) zoomed = it },
                )
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            TopControls(
                index = pagerState.currentPage,
                count = items.size,
                onBack = onClose,
                onDetails = { detailsFor = current },
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(Modifier.navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Filmstrip(
                    items = items,
                    currentIndex = pagerState.currentPage,
                    onSelect = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
                )
                ActionPill(
                    onShare = { context.shareMedia(listOf(current)) },
                    onMove = { onMove(current) },
                    onDelete = { onDelete(current) },
                    onDetails = { detailsFor = current },
                )
            }
        }
    }

    detailsFor?.let { DetailsSheet(it, onDismiss = { detailsFor = null }) }
}

@Composable
private fun TopControls(index: Int, count: Int, onBack: () -> Unit, onDetails: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(onClick = onBack, description = "Back") {
            Icon(GalleryIcons.Back, contentDescription = null, modifier = Modifier.size(28.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(18.dp), color = GalleryColors.Pill) {
                Text(
                    text = "${index + 1} / $count",
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
        Box {
            RoundButton(onClick = { menuOpen = true }, description = "More options") {
                Icon(GalleryIcons.More, contentDescription = null, modifier = Modifier.size(28.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Details") }, onClick = { menuOpen = false; onDetails() })
            }
        }
    }
}

@Composable
private fun RoundButton(onClick: () -> Unit, description: String, content: @Composable () -> Unit) {
    Surface(
        shape = CircleShape,
        color = GalleryColors.Pill,
        modifier = Modifier.size(56.dp).semantics { contentDescription = description },
        onClick = onClick,
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun ActionPill(onShare: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit, onDetails: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(40.dp),
        color = GalleryColors.Pill,
        modifier = Modifier.padding(bottom = 22.dp).height(ActionPillHeight - 22.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onShare) {
                Icon(GalleryIcons.Share, contentDescription = "Share", modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = onMove) {
                Icon(GalleryIcons.Folder, contentDescription = "Move to folder", modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = onDelete) {
                Icon(GalleryIcons.Delete, contentDescription = "Delete", modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = onDetails) {
                Icon(GalleryIcons.Info, contentDescription = "Details", modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun Filmstrip(items: List<MediaItem>, currentIndex: Int, onSelect: (Int) -> Unit) {
    val listState = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxWidth().height(FilmstripHeight)) {
        // Padding of half the viewport lets the current thumbnail sit in the middle.
        val sidePadding = (maxWidth / 2 - 46.dp).coerceAtLeast(0.dp)
        LaunchedEffect(currentIndex) { listState.animateScrollToItem(currentIndex) }
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = sidePadding),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(items, key = { _, item -> item.contentHash }) { index, item ->
                val isCurrent = index == currentIndex
                val width by animateDpAsState(if (isCurrent) 92.dp else 52.dp, label = "film-width")
                MediaImage(
                    uri = item.uri,
                    contentDescription = "Go to ${index + 1}",
                    modifier = Modifier
                        .width(width)
                        .height(if (isCurrent) 76.dp else 68.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(if (isCurrent) Modifier.border(BorderStroke(2.dp, Color.White), RoundedCornerShape(6.dp)) else Modifier)
                        .clickable { onSelect(index) },
                )
            }
        }
    }
}

/** A photo that supports pinch-zoom, pan while zoomed, and double-tap. Does not steal swipes at 1x. */
@Composable
private fun ZoomableImage(
    uri: String,
    contentDescription: String?,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    val isZoomed = scale > 1.01f
    LaunchedEffect(isZoomed) { onZoomChanged(isZoomed) }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = size.width * (s - 1f) / 2f
        val maxY = size.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multiTouch = event.changes.size > 1
                        // One finger at 1x is a pager swipe: leave it alone.
                        if (multiTouch || scale > 1.01f) {
                            val newScale = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                            scale = newScale
                            offset = if (newScale <= 1.01f) Offset.Zero else clamp(offset + event.calculatePan(), newScale)
                            event.changes.forEach { c: PointerInputChange -> if (c.positionChanged()) c.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    ) {
        MediaImage(
            uri = uri,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun VideoPage(
    item: MediaItem,
    active: Boolean,
    controlsVisible: Boolean,
    controlsBottomPadding: Dp,
    onTap: () -> Unit,
) {
    val context = LocalContext.current
    val videoView = remember(item.uri) { VideoView(context) }
    var player by remember(item.uri) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(item.uri) { mutableStateOf(false) }
    var playing by remember(item.uri) { mutableStateOf(true) }
    var muted by remember(item.uri) { mutableStateOf(false) }
    var positionMs by remember(item.uri) { mutableIntStateOf(0) }
    var durationMs by remember(item.uri) { mutableIntStateOf(item.durationMs.toInt().coerceAtLeast(1)) }

    // Seek bar: follows playback unless the user is dragging it.
    var seeking by remember(item.uri) { mutableStateOf(false) }
    val sliderState = remember(item.uri, durationMs) {
        SliderState(0f, 0, 0f..durationMs.toFloat())
    }
    LaunchedEffect(positionMs) {
        if (!seeking) sliderState.value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat())
    }

    DisposableEffect(videoView) {
        videoView.setOnPreparedListener { mp ->
            mp.isLooping = true
            player = mp
            durationMs = mp.duration.coerceAtLeast(1)
            prepared = true
        }
        videoView.setVideoURI(Uri.parse(item.uri))
        onDispose { videoView.stopPlayback() }
    }

    // Only the page on screen plays; neighbours stay paused at the start.
    LaunchedEffect(active, prepared, playing) {
        if (!prepared) return@LaunchedEffect
        if (active && playing) {
            if (!videoView.isPlaying) videoView.start()
        } else {
            if (videoView.isPlaying) videoView.pause()
            if (!active) videoView.seekTo(0)
        }
    }
    LaunchedEffect(muted, player) {
        val volume = if (muted) 0f else 1f
        player?.setVolume(volume, volume)
    }
    LaunchedEffect(active, prepared) {
        while (active && prepared) {
            positionMs = videoView.currentPosition
            delay(200)
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { videoView }, modifier = Modifier.fillMaxSize())
        // Transparent layer above the platform view so taps always reach Compose.
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) })

        if (controlsVisible && active) {
            Surface(
                shape = RoundedCornerShape(32.dp),
                color = GalleryColors.Pill,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp)
                    .padding(bottom = controlsBottomPadding)
                    .navigationBarsPadding(),
            ) {
                Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { playing = !playing }) {
                        Icon(
                            if (playing) GalleryIcons.Pause else GalleryIcons.Play,
                            contentDescription = if (playing) "Pause" else "Play",
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Text(
                        "${formatDuration(positionMs.toLong())} / ${formatDuration(durationMs.toLong())}",
                        fontSize = 14.sp,
                    )
                    Slider(
                        state = sliderState,
                        onValueChange = {
                            seeking = true
                            sliderState.value = it
                            videoView.seekTo(it.toInt())
                        },
                        onValueChangeFinished = { seeking = false },
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    IconButton(onClick = { muted = !muted }) {
                        Icon(
                            if (muted) GalleryIcons.VolumeOff else GalleryIcons.VolumeUp,
                            contentDescription = if (muted) "Unmute" else "Mute",
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsSheet(item: MediaItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val taken = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
        .format(Instant.ofEpochMilli(item.dateTakenMillis).atZone(ZoneId.systemDefault()))
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = GalleryColors.CardHigh) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).navigationBarsPadding()) {
            Text("Details", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            DetailRow("Name", item.displayName)
            DetailRow("Folder", item.relativePath.ifEmpty { "Unknown" })
            DetailRow("Taken", taken)
            DetailRow("Type", item.mimeType + if (item.isVideo) " · ${formatDuration(item.durationMs)}" else "")
            DetailRow("Size", Formatter.formatFileSize(context, item.sizeBytes))
            DetailRow("Hash", item.contentHash.take(16) + "…")
            DetailRow("Sync state", item.syncState.name)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.padding(vertical = 5.dp)) {
        Text(label, color = GalleryColors.Dim, fontSize = 14.sp, modifier = Modifier.width(96.dp))
        Text(value, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}
