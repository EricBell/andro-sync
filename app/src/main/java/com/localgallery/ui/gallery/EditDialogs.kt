package com.localgallery.ui.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.Album
import com.localgallery.data.MoveTargets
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

private const val NEW_FOLDER = "\u0000new"

/**
 * Picks the folder to move into: an existing folder Android allows for these items, or a new one under an allowed
 * top-level folder. Moving never copies the file, and sync only tells the NAS to move its copy.
 */
@Composable
fun MoveItemsDialog(
    count: Int,
    albums: List<Album>,
    roots: List<String>,
    onMove: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val folders = remember(albums, roots) { albums.filter { MoveTargets.isAllowed(it.relativePath, roots) } }
    var choice by remember { mutableStateOf<String?>(null) }
    var root by remember(roots) { mutableStateOf(roots.firstOrNull()) }
    var newName by remember { mutableStateOf("") }

    val newPath = root?.let { MoveTargets.normalize(it + newName.trim()) }.takeIf { newName.isNotBlank() }
    val target = if (choice == NEW_FOLDER) newPath else choice

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (count == 1) "Move 1 item to…" else "Move $count items to…") },
        text = {
            if (roots.isEmpty()) {
                Text("Android does not allow these items to be moved together.", fontSize = 14.sp)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(folders, key = { it.relativePath }) { album ->
                            ChoiceRow(
                                selected = choice == album.relativePath,
                                label = album.relativePath,
                                onClick = { choice = album.relativePath },
                            )
                        }
                        item(key = NEW_FOLDER) {
                            ChoiceRow(selected = choice == NEW_FOLDER, label = "New folder…", onClick = { choice = NEW_FOLDER })
                        }
                    }
                    if (choice == NEW_FOLDER) {
                        Row(Modifier.verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            roots.forEach { r ->
                                FilterChip(selected = root == r, onClick = { root = r }, label = { Text(r) })
                            }
                        }
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Folder name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (newName.isNotBlank() && newPath == null) {
                            Text("That folder name is not allowed.", color = GalleryColors.Warn, fontSize = 13.sp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { target?.let(onMove) }, enabled = target != null) { Text("Move") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun ChoiceRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, fontSize = 15.sp)
    }
}
