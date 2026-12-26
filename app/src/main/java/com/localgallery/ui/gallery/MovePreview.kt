package com.localgallery.ui.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.MoveSide
import com.localgallery.sync.PendingMove
import com.localgallery.ui.theme.GalleryColors

/** Held moves that share a side and the same pair of folders. */
data class MoveGroup(val side: MoveSide, val from: String, val to: String, val files: List<String>) {
    val title: String
        get() = if (from == to) "Renamed in $from" else "$from → $to"

    val subtitle: String
        get() = (if (side == MoveSide.DEVICE) "On this device" else "On the NAS") +
            " · " + if (files.size == 1) "1 file" else "${files.size} files"
}

/** Biggest group first. A file that is also renamed is shown as `old → new`. */
fun groupMoves(moves: List<PendingMove>): List<MoveGroup> = moves
    .groupBy { Triple(it.side, it.fromFolder, it.toFolder) }
    .map { (key, group) ->
        val names = group.map { if (it.fromName == it.toName) it.fromName else "${it.fromName} → ${it.toName}" }
        MoveGroup(key.first, key.second, key.third, names.sorted())
    }
    .sortedWith(compareByDescending<MoveGroup> { it.files.size }.thenBy { it.from }.thenBy { it.to })

/** What sync wants to move. Tapping a group lists its files. Nothing moves unless the user taps Move. */
@Composable
fun MovePreviewDialog(moves: List<PendingMove>, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val groups = remember(moves) { groupMoves(moves) }
    var open by remember(moves) { mutableStateOf(emptySet<Int>()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Move ${moves.size} files?") },
        text = {
            Column {
                Text(
                    "Nothing has been moved yet. Tap a line to see its files. To stop a move for good, untick " +
                        "the folder in Menu > Folders to sync.",
                    fontSize = 14.sp,
                )
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    groups.forEachIndexed { index, group ->
                        item {
                            Column(
                                Modifier.fillMaxWidth()
                                    .clickable { open = if (index in open) open - index else open + index }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(group.title, fontSize = 15.sp)
                                Text(group.subtitle, fontSize = 13.sp, color = GalleryColors.Dim)
                            }
                        }
                        if (index in open) {
                            items(group.files) { name ->
                                Text(name, fontSize = 13.sp, color = GalleryColors.Dim, modifier = Modifier.padding(start = 16.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Move") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Not now") } },
    )
}
