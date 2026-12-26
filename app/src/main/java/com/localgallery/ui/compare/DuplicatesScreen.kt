package com.localgallery.ui.compare

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.MediaItem
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.gallery.formatDuration
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

@Composable
fun DuplicatesScreen(
    state: DuplicatesState,
    onBack: () -> Unit,
    onRemove: () -> Unit,
    onCompare: (List<MediaItem>) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    var confirming by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val freed = Formatter.formatFileSize(context, state.extras.sumOf { it.sizeBytes })
    val count = state.extras.size

    Column(modifier.fillMaxSize().background(Color.Black).blockTouches().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("Remove duplicates", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            state.message?.let { item { Text(it, color = GalleryColors.Warn) } }

            item { Heading("Identical copies") }
            when {
                state.checking -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (state.total == 0) "Looking for files of the same size…" else "Comparing ${state.done + 1} of ${state.total}…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                state.extras.isEmpty() -> item { Text("No identical copies to remove.", color = GalleryColors.Dim) }
                else -> {
                    item {
                        Button(onClick = { confirming = true }, enabled = !state.removing) {
                            Text(if (state.removing) "Removing…" else "Remove $count extra ${if (count == 1) "copy" else "copies"} ($freed)")
                        }
                    }
                    items(state.extras, key = { "extra-${it.mediaStoreId}" }) { extra ->
                        Column {
                            Text("Remove: ${extra.relativePath}${extra.displayName}", fontSize = 14.sp)
                            Text("Keep: ${extra.keptRelativePath}${extra.keptDisplayName}", fontSize = 13.sp, color = GalleryColors.Dim)
                        }
                    }
                }
            }
            if (state.errors.isNotEmpty()) {
                item {
                    Text(
                        "${state.errors.size} file(s) couldn't be read and were left alone. First: ${state.errors.first()}",
                        color = GalleryColors.Warn,
                        fontSize = 13.sp,
                    )
                }
            }

            item { Heading("Likely duplicate videos") }
            item {
                Text(
                    if (state.likely.isEmpty()) {
                        "No videos share both length and picture size."
                    } else {
                        "Same length and picture size, but not identical. Compare them and delete by hand."
                    },
                    color = GalleryColors.Dim,
                    fontSize = 14.sp,
                )
            }
            items(state.likely, key = { group -> "likely-${group.first().contentHash}" }) { group ->
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        group.take(COMPARE_COUNT.last).forEach { video ->
                            MediaImage(video.uri, video.displayName, Modifier.weight(1f, fill = false).fillMaxWidth(0.25f).aspectRatio(1f))
                        }
                    }
                    TextButton(onClick = { onCompare(group.take(COMPARE_COUNT.last)) }) {
                        val length = formatDuration(group.first().durationMs)
                        Text(
                            if (group.size > COMPARE_COUNT.last) {
                                "Compare first ${COMPARE_COUNT.last} of ${group.size} ($length)"
                            } else {
                                "Compare ${group.size} videos ($length)"
                            },
                        )
                    }
                }
            }
        }
    }

    if (confirming) {
        val folders = state.extras.groupingBy { it.relativePath }.eachCount()
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Remove $count extra ${if (count == 1) "copy" else "copies"}?") },
            text = {
                Text(
                    folders.entries.joinToString("\n") { "${it.key}: ${it.value}" } +
                        "\n\nFrees $freed. These files are permanently deleted from this device, not sent to any trash. " +
                        "One identical copy of each stays, and nothing changes on the NAS or the other device.",
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    onRemove()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
}
