package com.localgallery.ui.folders

import com.localgallery.ui.gallery.MediaImage
import com.localgallery.data.prefs.AlbumSort
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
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
import com.localgallery.data.AlbumEdits
import com.localgallery.data.MediaItem
import com.localgallery.data.MoveTargets
import com.localgallery.ui.theme.GalleryColors

/** What a rename or move means for the other device, said before it happens. */
private const val OTHER_DEVICE_NOTE =
    "The other device follows only if the new folder is ticked in its Folders to sync. " +
        "Otherwise it keeps its copy where it is and stops syncing it."

/** Asks for an album name: a new album when [from] is null, otherwise a new name for [from]. */
@Composable
fun AlbumNameDialog(from: Album?, library: List<MediaItem>, onDone: (path: String) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(from?.name.orEmpty()) }
    val parent = from?.let { AlbumEdits.parentOf(it.relativePath) } ?: AlbumEdits.NEW_ALBUM_ROOT
    val path = AlbumEdits.child(parent, name)
    val unchanged = from != null && path == from.relativePath
    val problem = when {
        name.isBlank() || unchanged -> null
        path == null -> "That folder name is not allowed."
        else -> AlbumEdits.problem(library, from?.relativePath, path)
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (from == null) "New album" else "Rename album") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Album name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                problem?.let { Text(it, color = GalleryColors.Warn, fontSize = 13.sp) }
                Text(
                    if (from == null) "The selected files are moved into it." else OTHER_DEVICE_NOTE,
                    color = GalleryColors.Dim,
                    fontSize = 13.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { path?.let(onDone) }, enabled = path != null && !unchanged && problem == null) {
                Text(if (from == null) "Create and move" else "Rename")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** Where [album] can go: a top folder Android allows for its contents, or inside another album there. */
@Composable
fun MoveAlbumDialog(album: Album, albums: List<Album>, library: List<MediaItem>, onDone: (path: String) -> Unit, onCancel: () -> Unit) {
    val from = album.relativePath
    val folderName = from.trimEnd('/').substringAfterLast('/')
    val places = remember(albums, library, from) {
        val roots = MoveTargets.allowedRoots(AlbumEdits.itemsUnder(library, from))
        (roots + albums.map { it.relativePath }.filter { MoveTargets.isAllowed(it, roots) })
            .distinct()
            .filter { !it.startsWith(from) && it != AlbumEdits.parentOf(from) }
            .sorted()
    }
    var choice by remember { mutableStateOf<String?>(null) }
    val path = choice?.let { "$it$folderName/" }
    val problem = path?.let { AlbumEdits.problem(library, from, it) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Move \"${album.name}\" into…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(places, key = { it }) { place ->
                        Row(
                            Modifier.fillMaxWidth().clickable { choice = place }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == place, onClick = { choice = place })
                            Text(place, fontSize = 15.sp)
                        }
                    }
                }
                problem?.let { Text(it, color = GalleryColors.Warn, fontSize = 13.sp) }
                Text(OTHER_DEVICE_NOTE, color = GalleryColors.Dim, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = { path?.let(onDone) }, enabled = path != null && problem == null) { Text("Move") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** Which album to move [chosen] into: one of those Android allows for them, or a new one. */
@Composable
fun AlbumPickerDialog(chosen: List<MediaItem>, albums: List<Album>, library: List<MediaItem>, onPick: (path: String) -> Unit, onCancel: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        AlbumNameDialog(from = null, library = library, onDone = onPick, onCancel = { naming = false })
        return
    }
    val places = remember(albums, chosen) {
        val roots = MoveTargets.allowedRoots(chosen)
        sortAlbums(albums.filter { MoveTargets.isAllowed(it.relativePath, roots) }, AlbumSort.NAME)
    }
    val parents = remember(albums) { parentLabels(albums) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (chosen.size == 1) "Move 1 item to…" else "Move ${chosen.size} items to…") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item {
                    Text(
                        "+ New album",
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 12.dp),
                    )
                }
                items(places, key = { it.relativePath }) { album ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(album.relativePath) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MediaImage(album.cover.uri, null, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(album.name, fontSize = 15.sp)
                            parents[album.relativePath]?.let { Text(it, fontSize = 13.sp, color = GalleryColors.Dim) }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
