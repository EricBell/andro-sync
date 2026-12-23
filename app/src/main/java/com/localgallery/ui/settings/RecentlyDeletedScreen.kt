package com.localgallery.ui.settings

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

/**
 * Photos deleted from the synced folders, as the NAS trash holds them. A text list on purpose: the files are not on
 * this phone, so there is nothing to show a thumbnail of. Restoring needs the NAS.
 */
@Composable
fun RecentlyDeletedScreen(
    state: RecentlyDeletedUiState,
    bottomInset: Dp,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onRestore: () -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Row(Modifier.padding(start = 4.dp, top = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("Recently deleted", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (state.items.isNotEmpty()) {
                TextButton(onClick = onSelectAll) {
                    Text(if (state.selection.size == state.items.size) "Deselect all" else "Select all")
                }
            }
        }
        Text(
            "Photos and videos you deleted from the folders you sync. They are kept in the NAS trash, so you can bring " +
                "them back. Restoring moves the file back on the NAS and every device gets it on its next sync.",
            color = GalleryColors.Dim,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        state.message?.let { message ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = GalleryColors.CardHigh,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, fontSize = 13.sp, color = GalleryColors.Warn, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismissMessage) { Text("Dismiss") }
                }
            }
        }
        when {
            state.loading && state.items.isEmpty() -> Text("Loading…", color = GalleryColors.Dim, modifier = Modifier.padding(16.dp))
            state.offline -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Your NAS isn't reachable right now, so the deleted items can't be listed.", color = GalleryColors.Warn)
                TextButton(onClick = onRetry) { Text("Try again") }
            }
            state.items.isEmpty() -> Text("Nothing deleted recently.", color = GalleryColors.Dim, modifier = Modifier.padding(16.dp))
            else -> LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.items, key = { it.contentHash }) { item ->
                    val checked = item.contentHash in state.selection
                    Surface(shape = RoundedCornerShape(18.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.clickable(enabled = !state.restoring) { onToggle(item.contentHash) }
                                .padding(start = 8.dp, top = 6.dp, end = 16.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, enabled = !state.restoring, onCheckedChange = { onToggle(item.contentHash) })
                            Column(Modifier.weight(1f)) {
                                Text(item.displayName, fontSize = 16.sp)
                                Text(
                                    "${item.relativePath} · " +
                                        DateUtils.getRelativeTimeSpanString(item.deletedAtMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                                    fontSize = 12.sp,
                                    color = GalleryColors.Dim,
                                )
                            }
                            Text(Formatter.formatShortFileSize(context, item.sizeBytes), fontSize = 13.sp, color = GalleryColors.Dim)
                        }
                    }
                }
            }
        }
        if (state.items.isNotEmpty()) {
            Button(
                onClick = onRestore,
                enabled = state.selection.isNotEmpty() && !state.restoring,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp + bottomInset),
            ) {
                Text(
                    when {
                        state.restoring -> "Restoring…"
                        state.selection.isEmpty() -> "Select items to restore"
                        else -> "Restore ${state.selection.size}"
                    },
                )
            }
        }
    }
}
