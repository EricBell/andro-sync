package com.localgallery.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.ui.theme.GalleryColors

/** One confirmation for the whole selection, always (a single photo or many). */
@Composable
fun DeleteItemsDialog(count: Int, notSynced: Int, onConfirm: () -> Unit, onCancel: () -> Unit, allChecked: Boolean = false, albumName: String? = null) {
    val noun = if (count == 1) "photo or video" else "photos and videos"
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            val items = if (count == 1) "1 item" else "$count items"
            Text(if (albumName == null) "Delete $items?" else "Delete album \"$albumName\" ($items)?")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "The $noun will be removed from this phone. On the next sync the NAS copy is moved to its trash " +
                        "folder, and the other device removes it too. If the NAS is not reachable now, this waits until it is.",
                    fontSize = 14.sp,
                )
                if (albumName != null) Text("This includes anything in its subfolders.", fontSize = 14.sp)
                if (allChecked) {
                    Text(
                        "You ticked every file in this check, so none of them will be left.",
                        color = GalleryColors.Warn,
                        fontSize = 14.sp,
                    )
                }
                if (notSynced > 0) {
                    val which = if (notSynced == count) {
                        if (count == 1) "This one is" else "These are"
                    } else {
                        "$notSynced of these are"
                    }
                    Text(
                        "$which not in a folder chosen for sync, so any copy on the NAS stays there and nothing " +
                            "goes to the NAS trash. Only this phone loses it.",
                        color = GalleryColors.Warn,
                        fontSize = 14.sp,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** Some of the items are synced and the chosen album is not: say what each choice does. */
@Composable
fun SyncAlbumDialog(albumName: String, onSync: () -> Unit, onDoNotSync: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("\"$albumName\" is not synced") },
        text = {
            Text(
                "Moving synced photos into it stops syncing them. You can sync the album as well, which also " +
                    "uploads everything already in it.",
                fontSize = 14.sp,
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onSync) { Text("Move and sync the album") }
                TextButton(onClick = onDoNotSync) { Text("Move without syncing") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        },
    )
}
