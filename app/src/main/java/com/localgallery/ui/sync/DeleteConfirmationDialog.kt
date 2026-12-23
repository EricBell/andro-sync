package com.localgallery.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.sync.DeleteDirection
import com.localgallery.sync.PendingDelete
import com.localgallery.ui.theme.GalleryColors

private const val SHOWN_NAMES = 8

/**
 * The safety fuse (CLAUDE.md rule 4): a sync wanted to delete more than 10 files or more than 10 % of the library,
 * so nothing was deleted. This lists what, and only deletes if the user says so.
 */
@Composable
fun DeleteConfirmationDialog(items: List<PendingDelete>, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val local = items.filter { it.direction == DeleteDirection.LOCAL }
    val remote = items.filter { it.direction == DeleteDirection.REMOTE }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (items.size == 1) "Delete 1 file?" else "Delete ${items.size} files?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Sync paused because this is a lot of deletions at once. Nothing has been deleted yet. " +
                        "If you didn't expect this, choose Keep everything.",
                    color = GalleryColors.Warn,
                    fontSize = 14.sp,
                )
                if (local.isNotEmpty()) {
                    Group("Removed from this phone (deleted elsewhere)", local)
                }
                if (remote.isNotEmpty()) {
                    Group("Moved to the NAS trash (deleted on this phone)", remote)
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete ${items.size}") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Keep everything") } },
    )
}

@Composable
private fun Group(title: String, items: List<PendingDelete>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("$title (${items.size})", fontSize = 13.sp, color = GalleryColors.Dim)
        items.take(SHOWN_NAMES).forEach { Text("${it.relativePath}${it.displayName}", fontSize = 13.sp) }
        if (items.size > SHOWN_NAMES) Text("and ${items.size - SHOWN_NAMES} more", fontSize = 13.sp, color = GalleryColors.Dim)
    }
}
