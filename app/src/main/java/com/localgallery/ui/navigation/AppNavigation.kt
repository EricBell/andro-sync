package com.localgallery.ui.navigation

import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.LifecycleStartEffect
import com.localgallery.ui.details.DetailsSheet
import com.localgallery.data.MediaItem
import com.localgallery.sync.SyncState
import com.localgallery.ui.sync.DeleteConfirmationDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localgallery.ui.folders.AlbumsScreen
import com.localgallery.ui.folders.CollectionsScreen
import com.localgallery.data.Album
import com.localgallery.data.AlbumEdits
import com.localgallery.data.MoveTargets
import com.localgallery.data.folderNameOf
import com.localgallery.ui.folders.AlbumAction
import com.localgallery.ui.folders.AlbumNameDialog
import com.localgallery.ui.folders.AlbumPickerDialog
import com.localgallery.ui.folders.MoveAlbumDialog
import com.localgallery.ui.gallery.MovePreviewDialog
import com.localgallery.ui.gallery.DeleteItemsDialog
import com.localgallery.ui.gallery.GalleryScreen
import com.localgallery.ui.gallery.SyncAlbumDialog
import com.localgallery.ui.compare.COMPARE_COUNT
import com.localgallery.ui.compare.CheckScreen
import com.localgallery.ui.compare.CompareScreen
import com.localgallery.ui.compare.DuplicatesScreen
import com.localgallery.ui.compare.DuplicatesViewModel
import com.localgallery.sync.NameConflict
import com.localgallery.ui.conflicts.ConflictListScreen
import com.localgallery.ui.conflicts.ConflictScreen
import com.localgallery.ui.conflicts.ConflictsViewModel
import com.localgallery.ui.gallery.GalleryViewModel
import com.localgallery.ui.gallery.shareMedia
import com.localgallery.ui.onboarding.Permissions
import com.localgallery.ui.settings.MenuScreen
import com.localgallery.ui.settings.RecentlyDeletedScreen
import com.localgallery.ui.settings.SyncLogScreen
import com.localgallery.ui.settings.RecentlyDeletedViewModel
import com.localgallery.ui.settings.FolderSelectionScreen
import com.localgallery.ui.settings.FolderSelectionViewModel
import com.localgallery.ui.settings.SettingsScreen
import com.localgallery.ui.settings.SettingsViewModel
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons
import com.localgallery.ui.viewer.ViewerScreen

/** A delete or move the user started and has not confirmed yet. [fromViewer] means it is for the open photo. */
private data class PendingEdit(
    val move: Boolean,
    val hashes: Set<String>,
    val fromViewer: Boolean,
    /** Every file of a duplicate check is about to go, so nothing of it would be left. */
    val allChecked: Boolean = false,
    /** Set when a whole album is being deleted. */
    val albumName: String? = null,
    val albumPath: String? = null,
)

enum class Tab(val label: String, val icon: ImageVector) {
    Pictures("Pictures", GalleryIcons.Pictures),
    Albums("Albums", GalleryIcons.Albums),
    Collections("Collections", GalleryIcons.Collections),
    Menu("Menu", GalleryIcons.Menu),
}

/**
 * Adaptive shell: a floating bottom pill on phones, a navigation rail on wider windows (tablet/unfolded).
 * Owns which tab and which viewer item are showing; all media state comes from [GalleryViewModel].
 */
@Composable
fun GalleryApp(
    viewModel: GalleryViewModel,
    settingsViewModel: SettingsViewModel,
    folderViewModel: FolderSelectionViewModel,
    deletedViewModel: RecentlyDeletedViewModel,
    duplicatesViewModel: DuplicatesViewModel,
    conflictsViewModel: ConflictsViewModel,
    windowSizeClass: WindowSizeClass,
    allFilesGranted: Boolean,
    onOpenAllFilesSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val albumSort by viewModel.albumSort.collectAsStateWithLifecycle()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var tab by rememberSaveable { mutableStateOf(Tab.Pictures) }
    var viewerHash by rememberSaveable { mutableStateOf<String?>(null) }
    var showConflicts by rememberSaveable { mutableStateOf(false) }
    // The open conflict as "folder<tab>name", so it survives a rotation.
    var conflictKey by rememberSaveable { mutableStateOf<String?>(null) }
    val conflicts by conflictsViewModel.conflicts.collectAsStateWithLifecycle()
    val openConflict = { c: NameConflict -> conflictKey = "${c.relativePath}\t${c.displayName}" }
    var checkHashes by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var showDuplicates by rememberSaveable { mutableStateOf(false) }
    var compareHashes by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val library by viewModel.library.collectAsStateWithLifecycle()
    var showNasSettings by rememberSaveable { mutableStateOf(false) }
    var showDeleted by rememberSaveable { mutableStateOf(false) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    val logEntries by viewModel.logEntries.collectAsStateWithLifecycle()
    var selectionDetails by remember { mutableStateOf<List<MediaItem>?>(null) }
    var pendingEdit by remember { mutableStateOf<PendingEdit?>(null) }
    var showFolders by rememberSaveable { mutableStateOf(false) }
    var albumAction by remember { mutableStateOf<Pair<Album, AlbumAction>?>(null) }
    val currentAlbum by viewModel.currentAlbum.collectAsStateWithLifecycle()
    val currentAlbumName = currentAlbum?.let { folderNameOf(it) }
    val moveNotice by viewModel.moveNotice.collectAsStateWithLifecycle()
    val syncQuestion by viewModel.syncQuestion.collectAsStateWithLifecycle()
    val folderOptions by folderViewModel.options.collectAsStateWithLifecycle()
    val folderSummary by folderViewModel.summary.collectAsStateWithLifecycle()
    val nasFolderState by folderViewModel.nasState.collectAsStateWithLifecycle()
    val checkResult by viewModel.checkResult.collectAsStateWithLifecycle()
    // Android 17 needs the local-network permission before the NAS can be reached; ask when first testing.
    val appContext = LocalContext.current
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) settingsViewModel.testConnection() else settingsViewModel.onLocalNetworkDenied()
    }
    val onTestConnection = {
        if (Permissions.localNetworkGranted(appContext)) {
            settingsViewModel.testConnection()
        } else {
            localNetworkLauncher.launch(Permissions.LOCAL_NETWORK)
        }
    }
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()

    // Sync when the app comes to the foreground; if one is still running when we leave, WorkManager finishes it.
    LifecycleStartEffect(Unit) {
        viewModel.onAppStart()
        onStopOrDispose { viewModel.onAppStop() }
    }

    val syncState by viewModel.syncState.collectAsStateWithLifecycle()

    // Android 13+: ask once, when the first sync starts, so the "Syncing photos" notification can be shown.
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(syncState is SyncState.Syncing) {
        if (syncState is SyncState.Syncing && !askedNotifications && android.os.Build.VERSION.SDK_INT >= 33 &&
            appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    (syncState as? SyncState.AwaitingDeleteConfirmation)?.let { awaiting ->
        DeleteConfirmationDialog(
            items = awaiting.items,
            onConfirm = viewModel::confirmHeldDeletes,
            onCancel = viewModel::dismissHeldDeletes,
        )
    }

    // Held moves wait their turn, so they are never stacked on the delete question.
    val heldMoves by viewModel.heldMoves.collectAsStateWithLifecycle()
    val movePreview by viewModel.movePreview.collectAsStateWithLifecycle()
    if (movePreview && heldMoves.isNotEmpty() && syncState !is SyncState.AwaitingDeleteConfirmation) {
        MovePreviewDialog(
            moves = heldMoves,
            onConfirm = viewModel::confirmHeldMoves,
            onCancel = viewModel::declineHeldMoves,
        )
    }

    // Without All Files Access, Android itself asks before deleting files this app did not create.
    val systemDelete by viewModel.systemDelete.collectAsStateWithLifecycle()
    val systemDeleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onSystemDeleteResult(result.resultCode == android.app.Activity.RESULT_OK)
    }
    LaunchedEffect(systemDelete) {
        systemDelete?.let { systemDeleteLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }

    // The same prompt for photos the user chose to delete here.
    val userDelete by viewModel.userDeleteApproval.collectAsStateWithLifecycle()
    val userDeleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onUserDeleteResult(result.resultCode == android.app.Activity.RESULT_OK)
    }
    LaunchedEffect(userDelete) {
        userDelete?.let { userDeleteLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }

    val nasSummary by settingsViewModel.summary.collectAsStateWithLifecycle()

    val wide = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
    val columns = when (windowSizeClass.widthSizeClass) {
        WindowWidthSizeClass.Compact -> 3
        WindowWidthSizeClass.Medium -> 5
        else -> 7
    }
    val systemBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Room for the floating pill (78dp + 14dp margin + breathing space) so the last row is never hidden.
    val bottomInset = if (wide) systemBottom + 24.dp else systemBottom + 112.dp

    val visible = state.visibleItems
    val viewerIndex = viewerHash?.let { hash -> visible.indexOfFirst { it.contentHash == hash } } ?: -1

    /** In the viewer with a folder filter, a moved photo leaves the list, so step to its neighbour first. */
    fun move(hashes: Set<String>, path: String, fromViewer: Boolean) {
        if (fromViewer && state.selectedFolder != null && state.selectedFolder != path) {
            val index = visible.indexOfFirst { it.contentHash in hashes }
            viewerHash = (visible.getOrNull(index + 1) ?: visible.getOrNull(index - 1))?.contentHash
        }
        viewModel.moveToAlbum(hashes, path)
    }

    /** One tap to the current album; the picker if there is none yet, or Android will not have these there. */
    fun moveToCurrent(hashes: Set<String>, fromViewer: Boolean) {
        val roots = MoveTargets.allowedRoots(library.filter { it.contentHash in hashes })
        val target = currentAlbum
        if (target != null && MoveTargets.isAllowed(target, roots)) {
            move(hashes, target, fromViewer)
        } else {
            pendingEdit = PendingEdit(move = true, hashes = hashes, fromViewer = fromViewer)
        }
    }

    // The open item vanished (e.g. deleted on the device while viewing): leave the viewer.
    LaunchedEffect(viewerHash, viewerIndex) {
        if (viewerHash != null && viewerIndex < 0) viewerHash = null
    }

    BackHandler(enabled = viewerHash == null && state.selecting) { viewModel.exitSelection() }
    BackHandler(enabled = showNasSettings && tab == Tab.Menu) { showNasSettings = false }
    BackHandler(enabled = showFolders && tab == Tab.Menu) { showFolders = false }
    BackHandler(enabled = showDeleted && tab == Tab.Menu) { showDeleted = false }
    BackHandler(enabled = showLog) { showLog = false }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxSize()) {
            if (wide) {
                GalleryNavRail(selected = tab, onSelect = { tab = it })
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (showLog) {
                    SyncLogScreen(
                        entries = logEntries,
                        bottomInset = bottomInset,
                        onBack = { showLog = false },
                        conflicts = conflicts,
                        onOpenConflict = openConflict,
                        onOpenConflicts = { showConflicts = true },
                    )
                } else when (tab) {
                    Tab.Pictures -> GalleryScreen(
                        state = state,
                        mode = mode,
                        onModeChange = viewModel::setMode,
                        columns = columns,
                        bottomInset = bottomInset,
                        onRefresh = viewModel::pullToRefresh,
                        onStopSync = viewModel::stopSync,
                        onResumeSync = viewModel::resumeSync,
                        onReviewMoves = viewModel::reviewHeldMoves,
                        currentAlbumName = currentAlbumName,
                        onChangeAlbum = { pendingEdit = PendingEdit(move = true, hashes = state.selection, fromViewer = false) },
                        onOpen = { viewerHash = it.contentHash },
                        onStartSelecting = viewModel::startSelecting,
                        onLongPress = { viewModel.enterSelection(it.contentHash) },
                        onToggleSelect = { viewModel.toggleSelection(it.contentHash) },
                        onSelectFolder = viewModel::selectFolder,
                        onExitSelection = viewModel::exitSelection,
                        onSelectAll = {
                            val all = visible.map { it.contentHash }
                            if (state.selection.size == all.size) viewModel.clearSelection() else viewModel.selectAllVisible(all)
                        },
                        onShareSelection = {
                            context.shareMedia(visible.filter { it.contentHash in state.selection })
                        },
                        onMoveSelection = { moveToCurrent(state.selection, false) },
                        onDeleteSelection = { pendingEdit = PendingEdit(move = false, hashes = state.selection, fromViewer = false) },
                        onSelectionDetails = { selectionDetails = visible.filter { it.contentHash in state.selection } },
                        onCompareSelection = {
                            compareHashes = ArrayList(visible.map { it.contentHash }.filter { it in state.selection })
                        },
                        onRemoveDuplicates = { showDuplicates = true },
                        onCheckDuplicates = {
                            checkHashes = ArrayList(visible.map { it.contentHash }.filter { it in state.selection })
                        },
                        onDismissMessage = viewModel::dismissMessage,
                        onAllowAll = onOpenAppSettings,
                        onOpenSyncLog = { showLog = true },
                    )
                    Tab.Albums -> AlbumsScreen(
                        albums = albums,
                        sort = albumSort,
                        onSortChange = viewModel::setAlbumSort,
                        columns = if (wide) 5 else 2,
                        bottomInset = bottomInset,
                        onOpenAlbum = {
                            viewModel.selectFolder(it.relativePath)
                            tab = Tab.Pictures
                        },
                        onAlbumAction = { album, action ->
                            // With only some photos shared, part of a folder would be left behind.
                            if (state.limitedAccess) {
                                onOpenAppSettings()
                            } else if (action == AlbumAction.DELETE) {
                                pendingEdit = PendingEdit(
                                    move = false,
                                    hashes = AlbumEdits.itemsUnder(library, album.relativePath).map { it.contentHash }.toSet(),
                                    fromViewer = false,
                                    albumName = album.name,
                                    albumPath = album.relativePath,
                                )
                            } else {
                                albumAction = album to action
                            }
                        },
                    )
                    Tab.Collections -> CollectionsScreen()
                    Tab.Menu -> if (showNasSettings) {
                        SettingsScreen(
                            state = settingsState,
                            allFilesApplicable = Permissions.allFilesApplicable,
                            allFilesGranted = allFilesGranted,
                            bottomInset = bottomInset,
                            onBack = { showNasSettings = false },
                            onUrlChange = settingsViewModel::onUrlChange,
                            onUsernameChange = settingsViewModel::onUsernameChange,
                            onPasswordChange = settingsViewModel::onPasswordChange,
                            onTogglePasswordVisible = settingsViewModel::togglePasswordVisible,
                            onAllowCleartextChange = settingsViewModel::onAllowCleartextChange,
                            onForgetCertificate = settingsViewModel::forgetCertificate,
                            onTest = onTestConnection,
                            onOpenAppSettings = onOpenAppSettings,
                            onSave = settingsViewModel::save,
                            onTrustCertificate = settingsViewModel::trustCertificate,
                            onDismissCertificate = settingsViewModel::dismissCertificatePrompt,
                            onOpenAllFilesSettings = onOpenAllFilesSettings,
                        )
                    } else if (showDeleted) {
                        val deletedState by deletedViewModel.state.collectAsStateWithLifecycle()
                        // Loads every time the screen opens, because the list lives on the NAS and may have changed.
                        LaunchedEffect(Unit) { deletedViewModel.load() }
                        RecentlyDeletedScreen(
                            state = deletedState,
                            bottomInset = bottomInset,
                            onBack = { showDeleted = false },
                            onRetry = deletedViewModel::load,
                            onToggle = deletedViewModel::toggle,
                            onSelectAll = deletedViewModel::selectAll,
                            onRestore = deletedViewModel::restoreSelected,
                            onDismissMessage = deletedViewModel::dismissMessage,
                        )
                    } else if (showFolders) {
                        FolderSelectionScreen(
                            options = folderOptions,
                            nasState = nasFolderState,
                            onLoadNasFolders = folderViewModel::loadNasFolders,
                            onSelectAll = folderViewModel::selectAll,
                            onClearAll = folderViewModel::clearAll,
                            bottomInset = bottomInset,
                            onBack = { showFolders = false },
                            onToggle = folderViewModel::toggle,
                        )
                    } else {
                        MenuScreen(
                            allFilesApplicable = Permissions.allFilesApplicable,
                            allFilesGranted = allFilesGranted,
                            nasSummary = nasSummary,
                            onOpenNasSettings = { showNasSettings = true },
                            folderSummary = folderSummary,
                            onOpenFolders = { showFolders = true },
                            checkNasBusy = syncState is SyncState.Checking || syncState is SyncState.Syncing,
                            checkNasResult = checkResult,
                            onCheckNas = viewModel::checkNas,
                            onOpenRecentlyDeleted = { showDeleted = true },
                            onOpenSyncLog = { showLog = true },
                            conflictCount = conflicts.size,
                            onOpenConflicts = { showConflicts = true },
                            onOpenAllFilesSettings = onOpenAllFilesSettings,
                            bottomInset = bottomInset,
                        )
                    }
                }
                if (!wide && !(tab == Tab.Pictures && state.selecting)) {
                    FloatingNavBar(
                        selected = tab,
                        onSelect = { tab = it },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        if (viewerHash != null && viewerIndex >= 0) {
            ViewerScreen(
                items = visible,
                startIndex = viewerIndex,
                onClose = { viewerHash = null },
                onDelete = { pendingEdit = PendingEdit(move = false, hashes = setOf(it.contentHash), fromViewer = true) },
                onMove = { moveToCurrent(setOf(it.contentHash), true) },
                currentAlbumName = currentAlbumName,
                onChangeAlbum = { pendingEdit = PendingEdit(move = true, hashes = setOf(it.contentHash), fromViewer = true) },
                loadMetadata = viewModel::metadata,
            )
        }

        if (showDuplicates) {
            val duplicates by duplicatesViewModel.state.collectAsStateWithLifecycle()
            val approval by duplicatesViewModel.approval.collectAsStateWithLifecycle()
            val approvalLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
                duplicatesViewModel.onApprovalResult(result.resultCode == android.app.Activity.RESULT_OK)
            }
            LaunchedEffect(Unit) { duplicatesViewModel.open() }
            LaunchedEffect(approval) {
                approval?.let { approvalLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
            }
            DuplicatesScreen(
                state = duplicates,
                onBack = {
                    showDuplicates = false
                    duplicatesViewModel.close()
                },
                onRemove = duplicatesViewModel::removeExtras,
                onReview = { group -> checkHashes = ArrayList(group.map { it.contentHash }) },
            )
        }

        if (showConflicts) {
            ConflictListScreen(conflicts, onBack = { showConflicts = false }, onOpen = openConflict)
        }

        conflictKey?.let { key ->
            val conflict = NameConflict(key.substringBefore('\t'), key.substringAfter('\t'))
            val opened by conflictsViewModel.open.collectAsStateWithLifecycle()
            LaunchedEffect(key) { conflictsViewModel.open(conflict) }
            opened?.let {
                ConflictScreen(
                    state = it,
                    onBack = {
                        conflictKey = null
                        conflictsViewModel.close()
                    },
                    onFetch = conflictsViewModel::fetchNasCopy,
                    onResolve = conflictsViewModel::resolve,
                )
            }
        }

        checkHashes?.let { hashes ->
            val checked = hashes.mapNotNull { hash -> library.firstOrNull { it.contentHash == hash } }
            val check by duplicatesViewModel.selectionCheck.collectAsStateWithLifecycle()
            LaunchedEffect(checked) { duplicatesViewModel.checkSelected(checked) }
            CheckScreen(
                items = checked,
                state = check,
                onBack = {
                    checkHashes = null
                    duplicatesViewModel.closeSelectionCheck()
                },
                onDelete = { ticked, all ->
                    pendingEdit = PendingEdit(move = false, hashes = ticked, fromViewer = false, allChecked = all)
                },
            )
        }

        compareHashes?.let { hashes ->
            val compared = hashes.mapNotNull { hash -> library.firstOrNull { it.contentHash == hash } }
            // Deleting down to one leaves nothing to compare.
            LaunchedEffect(compared.size) { if (library.isNotEmpty() && compared.size < COMPARE_COUNT.first) compareHashes = null }
            if (compared.size >= COMPARE_COUNT.first) {
                CompareScreen(
                    items = compared,
                    onClose = { compareHashes = null },
                    onDelete = { pendingEdit = PendingEdit(move = false, hashes = setOf(it.contentHash), fromViewer = false) },
                    loadMetadata = viewModel::metadata,
                )
            }
        }
    }

    syncQuestion?.let { question ->
        SyncAlbumDialog(
            albumName = folderNameOf(question.path),
            onSync = { viewModel.answerSyncQuestion(true) },
            onDoNotSync = { viewModel.answerSyncQuestion(false) },
            onCancel = viewModel::cancelSyncQuestion,
        )
    }

    // At the bottom, by the buttons that made the move, and over the viewer too. It stays until dismissed or
    // replaced by the next move, so Undo is never lost to a timer.
    moveNotice?.let { notice ->
        // Sits above whatever else is at the bottom right now.
        val lift = when {
            viewerHash != null -> systemBottom + 200.dp
            tab == Tab.Pictures && state.selecting -> systemBottom + 160.dp
            else -> bottomInset
        }
        Box(Modifier.fillMaxSize().padding(bottom = lift, start = 16.dp, end = 16.dp)) {
            Surface(shape = RoundedCornerShape(20.dp), color = GalleryColors.CardHigh, modifier = Modifier.align(Alignment.BottomCenter)) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice.text, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false).padding(vertical = 8.dp))
                    if (notice.move != null) TextButton(onClick = viewModel::undoMove) { Text("Undo") }
                    TextButton(onClick = viewModel::dismissMoveNotice) { Text("Dismiss") }
                }
            }
        }
    }

    selectionDetails?.let { DetailsSheet(it, viewModel::metadata, onDismiss = { selectionDetails = null }) }

    albumAction?.let { (album, action) ->
        val onDone = { path: String ->
            albumAction = null
            viewModel.moveAlbum(album.relativePath, path)
        }
        if (action == AlbumAction.RENAME) {
            AlbumNameDialog(from = album, library = library, onDone = onDone, onCancel = { albumAction = null })
        } else {
            MoveAlbumDialog(album, albums, library, onDone = onDone, onCancel = { albumAction = null })
        }
    }

    pendingEdit?.let { edit ->
        if (edit.move) {
            AlbumPickerDialog(
                chosen = library.filter { it.contentHash in edit.hashes },
                albums = albums,
                library = library,
                onPick = { path ->
                    pendingEdit = null
                    move(edit.hashes, path, edit.fromViewer)
                },
                onCancel = { pendingEdit = null },
            )
        } else {
            val syncScope by folderViewModel.syncScope.collectAsStateWithLifecycle()
            DeleteItemsDialog(
                count = edit.hashes.size,
                allChecked = edit.allChecked,
                albumName = edit.albumName,
                notSynced = syncScope.countOutside(library.filter { it.contentHash in edit.hashes }.map { it.relativePath }),
                onConfirm = {
                    pendingEdit = null
                    if (edit.fromViewer) {
                        // Stay in the viewer: step to the neighbouring photo before this one disappears.
                        val index = visible.indexOfFirst { it.contentHash in edit.hashes }
                        viewerHash = (visible.getOrNull(index + 1) ?: visible.getOrNull(index - 1))?.contentHash
                    }
                    viewModel.deleteItems(edit.hashes)
                    edit.albumPath?.let(viewModel::forgetAlbum)
                },
                onCancel = { pendingEdit = null },
            )
        }
    }
}

@Composable
private fun FloatingNavBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(40.dp),
        color = GalleryColors.Pill,
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .fillMaxWidth()
            .height(78.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { tab ->
                val active = tab == selected
                Column(
                    Modifier
                        .weight(1f)
                        .height(60.dp)
                        .background(
                            if (active) GalleryColors.PillActive else Color.Transparent,
                            RoundedCornerShape(30.dp),
                        )
                        .clickable { onSelect(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(tab.icon, contentDescription = null, modifier = Modifier.size(24.dp))
                    Text(
                        tab.label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryNavRail(selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationRail(containerColor = Color(0xFF111111)) {
        Tab.entries.forEach { tab ->
            NavigationRailItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label, fontSize = 11.sp, maxLines = 1) },
            )
        }
    }
}
