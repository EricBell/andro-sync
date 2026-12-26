package com.localgallery.ui.folders

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.localgallery.data.Album
import com.localgallery.data.AlbumEdits
import com.localgallery.data.prefs.AlbumSort
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

/** The Albums tab: one cover per device folder. Tapping an album filters the Pictures grid to it. */
@Composable
fun AlbumsScreen(
    albums: List<Album>,
    sort: AlbumSort,
    onSortChange: (AlbumSort) -> Unit,
    columns: Int,
    bottomInset: Dp,
    onOpenAlbum: (Album) -> Unit,
    onNewAlbum: () -> Unit,
    onAlbumAction: (Album, AlbumAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sorted = remember(albums, sort) { sortAlbums(albums, sort) }
    val parents = remember(albums) { parentLabels(albums) }
    var query by rememberSaveable { mutableStateOf("") }
    val match = jumpIndex(sorted, query)
    val gridState = rememberLazyGridState()

    // Order matters: after a change of sort the grid goes to the top, then on to the typed album if there is one.
    LaunchedEffect(sort) { gridState.scrollToItem(0) }
    LaunchedEffect(query, sort, match) { if (match >= 0) gridState.scrollToItem(match) }

    ResizeForKeyboard()
    // Keeps room to scroll the last rows above the keyboard.
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()

    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 20.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Albums", fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onNewAlbum) { Text("New album") }
            SortMenu(sort, onSortChange)
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Jump to album") },
            trailingIcon = if (query.isEmpty()) {
                null
            } else {
                { IconButton(onClick = { query = "" }) { Icon(GalleryIcons.Close, contentDescription = "Clear") } }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { sorted.getOrNull(match)?.let(onOpenAlbum) }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        if (query.isNotBlank() && match < 0) {
            Text(
                "No album starts with \"${query.trim()}\"",
                color = GalleryColors.Dim,
                modifier = Modifier.padding(start = 18.dp, top = 6.dp),
            )
        }
        if (sorted.isEmpty()) {
            Text("No albums yet", color = GalleryColors.Dim, modifier = Modifier.padding(18.dp))
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = max(bottomInset, keyboard)),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize().padding(top = 16.dp),
            ) {
                itemsIndexed(sorted, key = { _, album -> album.relativePath }) { index, album ->
                    Column(Modifier.clickable { onOpenAlbum(album) }) {
                        val shape = RoundedCornerShape(20.dp)
                        Box(
                            if (index == match) {
                                Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape)
                            } else {
                                Modifier
                            },
                        ) {
                            MediaImage(
                                uri = album.cover.uri,
                                contentDescription = null,
                                modifier = Modifier.aspectRatio(1f).clip(shape),
                            )
                        }
                        Row(verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                                Text(album.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                parents[album.relativePath]?.let { Text(it, fontSize = 13.sp, color = GalleryColors.Dim) }
                                Text("${album.itemCount}", fontSize = 13.sp, color = GalleryColors.Dim)
                            }
                            AlbumMenu(album) { onAlbumAction(album, it) }
                        }
                    }
                }
            }
        }
    }
}

enum class AlbumAction(val label: String) { RENAME("Rename"), MOVE("Move"), DELETE("Delete") }

/** The ⋮ on an album. Android's top folders offer nothing; folders outside them can only be deleted. */
@Composable
private fun AlbumMenu(album: Album, onAction: (AlbumAction) -> Unit) {
    val actions = AlbumAction.entries.filter {
        if (it == AlbumAction.DELETE) AlbumEdits.canDelete(album.relativePath) else AlbumEdits.canRename(album.relativePath)
    }
    if (actions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Text("⋮", fontSize = 20.sp) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    onClick = {
                        open = false
                        onAction(action)
                    },
                )
            }
        }
    }
}

@Composable
private fun SortMenu(sort: AlbumSort, onSortChange: (AlbumSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text("Sort: ${sort.label}")
            Icon(GalleryIcons.DropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            AlbumSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    trailingIcon = if (option == sort) {
                        { Icon(GalleryIcons.Check, contentDescription = "Selected") }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        onSortChange(option)
                    },
                )
            }
        }
    }
}

private val AlbumSort.label: String
    get() = when (this) {
        AlbumSort.NAME -> "Name"
        AlbumSort.CREATED -> "Date created"
    }

/** While this tab is showing, the keyboard reports its height instead of panning the whole window. */
@Composable
private fun ResizeForKeyboard() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val previous = window.attributes.softInputMode
        @Suppress("DEPRECATION") // Still the way to get keyboard insets below Android 11.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(previous) }
    }
}
