package com.localgallery.ui.details

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import com.localgallery.ui.gallery.formatDuration
import com.localgallery.ui.theme.GalleryColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private sealed interface Loaded {
    data object Reading : Loaded

    data class Done(val metadata: MediaMetadata?) : Loaded
}

/** Properties of one item, or a summary when [items] holds several. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(items: List<MediaItem>, loadMetadata: suspend (MediaItem) -> MediaMetadata?, onDismiss: () -> Unit) {
    if (items.isEmpty()) return
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = GalleryColors.CardHigh) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
                .navigationBarsPadding(),
        ) {
            Text("Details", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            SelectionContainer {
                Column {
                    val single = items.singleOrNull()
                    if (single != null) {
                        ItemDetails(single, loadMetadata)
                    } else {
                        val context = LocalContext.current
                        summaryLines(items, ZoneId.systemDefault()) { Formatter.formatFileSize(context, it) }
                            .forEach { DetailRow(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemDetails(item: MediaItem, loadMetadata: suspend (MediaItem) -> MediaMetadata?) {
    val context = LocalContext.current
    val loaded by produceState<Loaded>(Loaded.Reading, item.contentHash) { value = Loaded.Done(loadMetadata(item)) }
    val taken = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
        .format(Instant.ofEpochMilli(item.dateTakenMillis).atZone(ZoneId.systemDefault()))

    DetailRow(DetailLine("Name", item.displayName))
    DetailRow(DetailLine("Path", item.relativePath + item.displayName))
    DetailRow(DetailLine("Taken", taken))
    DetailRow(DetailLine("Type", item.mimeType + if (item.isVideo) " · ${formatDuration(item.durationMs)}" else ""))
    DetailRow(DetailLine("Size", Formatter.formatFileSize(context, item.sizeBytes)))
    when (val state = loaded) {
        Loaded.Reading -> Note("Reading the file…")
        is Loaded.Done -> state.metadata?.let { metadataLines(it).forEach { line -> DetailRow(line) } }
            ?: Note("Couldn't read more details from this file.")
    }
    DetailRow(DetailLine("Hash", item.contentHash.take(16) + "…"))
    DetailRow(DetailLine("Sync state", item.syncState.name))
}

@Composable
private fun Note(text: String) {
    Text(text, color = GalleryColors.Dim, fontSize = 13.sp, modifier = Modifier.padding(vertical = 5.dp))
}

@Composable
private fun DetailRow(line: DetailLine) {
    Row(Modifier.padding(vertical = 5.dp)) {
        Text(line.label, color = GalleryColors.Dim, fontSize = 14.sp, modifier = Modifier.width(96.dp))
        Text(line.value, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}
