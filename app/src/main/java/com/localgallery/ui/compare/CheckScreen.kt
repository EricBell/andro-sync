package com.localgallery.ui.compare

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.MediaItem
import com.localgallery.data.SelectionCheck
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.gallery.formatDuration
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

/** How many selected items can be checked against each other. */
val CHECK_COUNT = 2..20

/** The verdict on one item, given who else is still there. */
fun verdict(item: MediaItem, result: SelectionCheck, present: Set<String>): String {
    if (item.contentHash in result.unknown) return "Couldn't compare (unreadable, or too dark or plain)"
    val index = result.same.indexOfFirst { item.contentHash in it }
    if (index < 0 || result.same[index].count { it in present } < 2) return "Different from the others"
    val what = if (item.isVideo) "Same video" else "Same picture"
    return if (result.same.size == 1) "$what, different file" else "$what, different file (group ${index + 1})"
}

/** Selected files side by side with a verdict each. Any of them can be ticked and deleted, whatever the verdict. */
@Composable
fun CheckScreen(
    items: List<MediaItem>,
    state: CheckState,
    onBack: () -> Unit,
    onDelete: (ticked: Set<String>, all: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var ticked by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var playing by rememberSaveable { mutableStateOf<String?>(null) }
    val present = items.map { it.contentHash }.toSet()
    val chosen = ticked.filter { it in present }.toSet()

    Column(modifier.fillMaxSize().background(Color.Black).blockTouches().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("Check duplicates", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
        }
        if (state.result == null && state.error == null) {
            Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Comparing…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        state.error?.let { Text(it, color = GalleryColors.Warn, modifier = Modifier.padding(horizontal = 18.dp)) }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            // Matches are listed together, in the order of their groups.
            val order = items.sortedBy { item ->
                state.result?.same?.indexOfFirst { item.contentHash in it }?.takeIf { it >= 0 } ?: Int.MAX_VALUE
            }
            items(order, key = { it.contentHash }) { item ->
                val hash = item.contentHash
                Column {
                    Box(Modifier.fillMaxWidth().height(200.dp)) {
                        if (item.isVideo && playing == hash) {
                            VideoPane(item)
                        } else {
                            MediaImage(
                                uri = item.uri,
                                contentDescription = item.displayName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().clickable(enabled = item.isVideo) { playing = hash },
                            )
                            if (item.isVideo) {
                                Icon(
                                    GalleryIcons.Play,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = hash in chosen,
                            onCheckedChange = { on -> ticked = ArrayList(if (on) chosen + hash else chosen - hash) },
                        )
                        Column {
                            state.result?.let { Text(verdict(item, it, present), fontWeight = FontWeight.SemiBold) }
                            Text("${item.relativePath}${item.displayName}", fontSize = 14.sp)
                            Text(
                                listOfNotNull(
                                    Formatter.formatFileSize(context, item.sizeBytes),
                                    DateUtils.formatDateTime(
                                        context,
                                        item.dateTakenMillis,
                                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR,
                                    ),
                                    if (item.isVideo) formatDuration(item.durationMs) else null,
                                ).joinToString(" · "),
                                fontSize = 13.sp,
                                color = GalleryColors.Dim,
                            )
                        }
                    }
                }
            }
        }
        Button(
            onClick = { onDelete(chosen, chosen.size == items.size) },
            enabled = chosen.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(18.dp),
        ) { Text(if (chosen.isEmpty()) "Tick the files to delete" else "Delete ${chosen.size}") }
    }
}
