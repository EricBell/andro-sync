@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.localgallery.ui.gallery

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.MediaItem
import com.localgallery.sync.PillKind
import com.localgallery.sync.SyncPill
import com.localgallery.ui.compare.CHECK_COUNT
import com.localgallery.ui.compare.COMPARE_COUNT
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons
import com.localgallery.sync.PillAction

/**
 * The Pictures tab: month-grouped grid, folder filter, pull-to-refresh, multi-select shell.
 * Stateless; all state lives in [GalleryViewModel].
 */
@Composable
fun GalleryScreen(
    state: GalleryUiState,
    mode: GalleryMode,
    onModeChange: (GalleryMode) -> Unit,
    columns: Int,
    bottomInset: Dp,
    onRefresh: () -> Unit,
    onOpen: (MediaItem) -> Unit,
    onStartSelecting: () -> Unit,
    onLongPress: (MediaItem) -> Unit,
    onToggleSelect: (MediaItem) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onExitSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onShareSelection: () -> Unit,
    onMoveSelection: () -> Unit,
    onDeleteSelection: () -> Unit,
    onSelectionDetails: () -> Unit,
    onCompareSelection: () -> Unit,
    onCheckDuplicates: () -> Unit,
    onRemoveDuplicates: () -> Unit,
    onDismissMessage: () -> Unit,
    onAllowAll: () -> Unit,
    onOpenSyncLog: () -> Unit,
    onStopSync: () -> Unit,
    onResumeSync: () -> Unit,
    onReviewMoves: () -> Unit,
    /** The album "Move to" goes to, or null before one has been chosen. */
    currentAlbumName: String?,
    onChangeAlbum: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            if (state.selecting) {
                SelectionTopBar(
                    mode = mode,
                    onModeChange = onModeChange,
                    count = state.selection.size,
                    allSelected = state.selection.size == state.visibleItems.size && state.visibleItems.isNotEmpty(),
                    onClose = onExitSelection,
                    onToggleAll = onSelectAll,
                )
            } else {
                TopBar(mode, onModeChange, onStartSelecting, onRefresh, onRemoveDuplicates) { stripModifier ->
                    if (state.folders.size > 1) {
                        FolderChips(state, onSelectFolder, stripModifier)
                    } else {
                        Spacer(stripModifier)
                    }
                }
            }
            if (state.limitedAccess) LimitedAccessBanner(onAllowAll)
            state.pill?.let { StatusPill(it, if (it.reviewsMoves) onReviewMoves else onOpenSyncLog, onStopSync, onResumeSync) }
            state.message?.let { MessageBanner(it, onDismissMessage) }

            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier.weight(1f),
            ) {
                when {
                    !state.loaded -> CenteredStatus { CircularProgressIndicator() }
                    state.visibleItems.isEmpty() -> CenteredStatus {
                        Text(
                            text = when {
                                state.totalCount > 0 -> "Nothing in this folder"
                                state.limitedAccess -> "No photos are shared with this app yet. Allow all to see your library."
                                else -> "No photos or videos yet"
                            },
                            color = GalleryColors.Dim,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                    // Keyed on the access level: thumbnails that failed to load while access was limited would
                    // otherwise stay blank after the user allows all, because finished requests are not retried.
                    else -> key(state.limitedAccess) {
                        // The selection bar grows a line for the album, so the last row needs more room then.
                        MediaGrid(state, columns, if (state.selecting) bottomInset + 56.dp else bottomInset, onOpen, onLongPress, onToggleSelect)
                    }
                }
            }
        }

        if (state.selecting) {
            SelectionBar(
                mode = mode,
                count = state.selection.size,
                onShare = onShareSelection,
                onMove = onMoveSelection,
                currentAlbumName = currentAlbumName,
                onChangeAlbum = onChangeAlbum,
                onDelete = onDeleteSelection,
                onDetails = onSelectionDetails,
                onCompare = onCompareSelection,
                onCheckDuplicates = onCheckDuplicates,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun MediaGrid(
    state: GalleryUiState,
    columns: Int,
    bottomInset: Dp,
    onOpen: (MediaItem) -> Unit,
    onLongPress: (MediaItem) -> Unit,
    onToggleSelect: (MediaItem) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        contentPadding = PaddingValues(bottom = bottomInset),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        state.sections.forEach { section ->
            item(key = "header-${section.key}", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = section.label,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 10.dp),
                )
            }
            items(section.items, key = { it.contentHash }) { item ->
                val selected = item.contentHash in state.selection
                GridThumb(
                    item = item,
                    selecting = state.selecting,
                    selected = selected,
                    onClick = { if (state.selecting) onToggleSelect(item) else onOpen(item) },
                    onLongClick = { if (state.selecting) onToggleSelect(item) else onLongPress(item) },
                )
            }
        }
    }
}

@Composable
private fun GridThumb(
    item: MediaItem,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val scale by animateFloatAsState(if (selected) 0.86f else 1f, label = "thumb-scale")
    Box(
        Modifier
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(if (selected) RoundedCornerShape(6.dp) else RoundedCornerShape(0.dp))
            .semantics {
                contentDescription = item.displayName
                this.selected = selected
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        MediaImage(uri = item.uri, contentDescription = null, modifier = Modifier.fillMaxSize())
        if (item.isVideo) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(GalleryIcons.Play, contentDescription = "Video", modifier = Modifier.size(18.dp), tint = Color.White)
                Text(formatDuration(item.durationMs), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (selecting) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (selected) GalleryColors.Accent else Color(0x40000000))
                    .border(2.dp, if (selected) GalleryColors.Accent else Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(GalleryIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    mode: GalleryMode,
    onModeChange: (GalleryMode) -> Unit,
    onStartSelecting: () -> Unit,
    onRefresh: () -> Unit,
    onRemoveDuplicates: () -> Unit,
    /** Fills the space between the mode and the menu; it must use the modifier it is given. */
    middle: @Composable (Modifier) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeMenu(mode, onModeChange)
        middle(Modifier.weight(1f))
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(GalleryIcons.More, contentDescription = "More options", modifier = Modifier.size(28.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Select") }, onClick = { menuOpen = false; onStartSelecting() })
                DropdownMenuItem(text = { Text("Refresh") }, onClick = { menuOpen = false; onRefresh() })
                if (mode == GalleryMode.COMPARE) {
                    DropdownMenuItem(text = { Text("Remove duplicates") }, onClick = { menuOpen = false; onRemoveDuplicates() })
                }
            }
        }
    }
}

@Composable
private fun ModeMenu(mode: GalleryMode, onModeChange: (GalleryMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(mode.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Icon(GalleryIcons.DropDown, contentDescription = "Change mode")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            GalleryMode.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    trailingIcon = if (option == mode) {
                        { Icon(GalleryIcons.Check, contentDescription = "Selected") }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        onModeChange(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectionTopBar(
    mode: GalleryMode,
    onModeChange: (GalleryMode) -> Unit,
    count: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onToggleAll: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // A phone has no room for the word next to the mode and both buttons, so it shows just the number.
        val narrow = maxWidth < 480.dp
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(GalleryIcons.Close, contentDescription = "Cancel selection", modifier = Modifier.size(28.dp))
            }
            ModeMenu(mode, onModeChange)
            Text(
                text = when {
                    narrow -> "$count"
                    count == 0 -> "Select items"
                    else -> "$count selected"
                },
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            TextButton(onClick = onToggleAll) { Text(if (allSelected) "Deselect all" else "Select all") }
        }
    }
}

@Composable
private fun FolderChips(state: GalleryUiState, onSelectFolder: (String?) -> Unit, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    // Keeps the chosen folder in sight, e.g. after opening an album: the strip is narrow. "All" is item 0.
    val chosen = state.folders.indexOfFirst { it.relativePath == state.selectedFolder } + 1
    LaunchedEffect(chosen) {
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo.any {
            it.index == chosen && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset
        }
        if (!visible) listState.scrollToItem(chosen)
    }
    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        item(key = "all") {
            FilterChip(
                selected = state.selectedFolder == null,
                onClick = { onSelectFolder(null) },
                label = { Text("All ${state.totalCount}") },
            )
        }
        items(state.folders, key = { it.relativePath }) { folder ->
            FilterChip(
                selected = state.selectedFolder == folder.relativePath,
                onClick = { onSelectFolder(folder.relativePath) },
                label = { Text("${folder.name} ${folder.count}") },
            )
        }
    }
}

@Composable
private fun LimitedAccessBanner(onAllowAll: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = GalleryColors.CardHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Only some photos are visible.",
                fontSize = 13.sp,
                color = GalleryColors.Warn,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAllowAll) { Text("Allow all") }
        }
    }
}

/** One line of sync status; tapping it opens the sync log, or the held moves when some are waiting. */
@Composable
private fun StatusPill(pill: SyncPill, onClick: () -> Unit, onStop: () -> Unit, onResume: () -> Unit) {
    val color = when (pill.kind) {
        PillKind.NEUTRAL, PillKind.BUSY -> GalleryColors.Dim
        PillKind.OK -> GalleryColors.Ok
        PillKind.WARN -> GalleryColors.Warn
        PillKind.ERROR -> GalleryColors.Error
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = GalleryColors.CardHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                pill.text,
                fontSize = 13.sp,
                color = color,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp),
            )
            when (pill.action) {
                PillAction.STOP -> TextButton(onClick = onStop) { Text("Stop") }
                PillAction.RESUME -> TextButton(onClick = onResume) { Text("Resume") }
                null -> Unit
            }
        }
    }
}

@Composable
private fun MessageBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = GalleryColors.CardHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, fontSize = 13.sp, color = GalleryColors.Warn, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

@Composable
private fun SelectionBar(
    mode: GalleryMode,
    count: Int,
    onShare: () -> Unit,
    onMove: () -> Unit,
    currentAlbumName: String?,
    onChangeAlbum: () -> Unit,
    onDelete: () -> Unit,
    onDetails: () -> Unit,
    onCompare: () -> Unit,
    onCheckDuplicates: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = count > 0
    Surface(shape = RoundedCornerShape(36.dp), color = GalleryColors.Pill, modifier = modifier) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (SelectionActionKind.MOVE in mode.actions) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onMove, enabled = enabled, modifier = Modifier.weight(1f, fill = false)) {
                    Icon(GalleryIcons.Folder, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(
                        if (currentAlbumName == null) "  Move to album" else "  Move to \"$currentAlbumName\"",
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                if (currentAlbumName != null) {
                    TextButton(onClick = onChangeAlbum, enabled = enabled) { Text("Change album") }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            mode.actions.forEach { action ->
                when (action) {
                    SelectionActionKind.CHECK_DUPLICATES ->
                        SelectionAction(GalleryIcons.Compare, "Check duplicates", count in CHECK_COUNT, onCheckDuplicates)
                    SelectionActionKind.COMPARE ->
                        SelectionAction(GalleryIcons.Compare, "Compare", count in COMPARE_COUNT, onCompare)
                    SelectionActionKind.SHARE -> SelectionAction(GalleryIcons.Share, "Share", enabled, onShare)
                    SelectionActionKind.MOVE -> Unit // the line above
                    SelectionActionKind.DELETE -> SelectionAction(GalleryIcons.Delete, "Delete", enabled, onDelete)
                    SelectionActionKind.DETAILS -> SelectionAction(GalleryIcons.Info, "Details", enabled, onDetails)
                }
            }
        }
        }
    }
}

@Composable
private fun SelectionAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f))
        }
    }
}

@Composable
private fun CenteredStatus(content: @Composable () -> Unit) {
    // Scrollable so pull-to-refresh still works on an empty library.
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}
