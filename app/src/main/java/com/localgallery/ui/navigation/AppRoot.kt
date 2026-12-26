package com.localgallery.ui.navigation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.localgallery.ui.compare.DuplicatesViewModel
import com.localgallery.ui.conflicts.ConflictsViewModel
import com.localgallery.ui.gallery.GalleryViewModel
import com.localgallery.ui.onboarding.MediaAccess
import com.localgallery.ui.onboarding.Permissions
import com.localgallery.ui.onboarding.PermissionsScreen
import com.localgallery.ui.settings.FolderSelectionViewModel
import com.localgallery.ui.settings.RecentlyDeletedViewModel
import com.localgallery.ui.settings.SettingsViewModel

/**
 * Decides between the permissions screen and the gallery. Permission state is re-read every time the app
 * resumes, so granting access from system Settings is picked up automatically.
 */
@Composable
fun AppRoot(
    viewModel: GalleryViewModel,
    settingsViewModel: SettingsViewModel,
    folderViewModel: FolderSelectionViewModel,
    deletedViewModel: RecentlyDeletedViewModel,
    duplicatesViewModel: DuplicatesViewModel,
    conflictsViewModel: ConflictsViewModel,
    windowSizeClass: WindowSizeClass,
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(Permissions.read(context)) }
    var mediaDenied by remember { mutableStateOf(false) }
    // Skip onboarding when full media access is already held. Limited access does not count, so a user who
    // shared only selected photos stays on onboarding (Continue disabled) until they allow all. If full access
    // is later reduced to limited while the app is open, the gallery stays up and shows a banner instead;
    // if it is revoked entirely, onboarding returns.
    var continued by rememberSaveable { mutableStateOf(status.media) }

    LifecycleResumeEffect(Unit) {
        status = Permissions.read(context)
        onPauseOrDispose { }
    }

    val mediaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        status = Permissions.read(context)
        mediaDenied = !status.media && status.mediaAccess == MediaAccess.DENIED
    }
    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        status = Permissions.read(context)
    }

    LaunchedEffect(status.mediaAccess) {
        viewModel.onMediaAccessChanged(status.mediaAccess)
    }

    if (status.mediaAccess == MediaAccess.DENIED || !continued) {
        PermissionsScreen(
            status = status,
            mediaDenied = mediaDenied,
            onAllowMedia = { mediaLauncher.launch(Permissions.media) },
            onAllowLocation = { locationLauncher.launch(Permissions.LOCATION) },
            onOpenAllFiles = { context.openAllFilesSettings() },
            onOpenAppSettings = { context.startActivity(Permissions.appSettingsIntent(context)) },
            onContinue = { continued = true },
        )
    } else {
        GalleryApp(
            viewModel = viewModel,
            settingsViewModel = settingsViewModel,
            folderViewModel = folderViewModel,
            deletedViewModel = deletedViewModel,
            duplicatesViewModel = duplicatesViewModel,
            conflictsViewModel = conflictsViewModel,
            windowSizeClass = windowSizeClass,
            allFilesGranted = status.allFiles,
            onOpenAllFilesSettings = { context.openAllFilesSettings() },
            onOpenAppSettings = { context.startActivity(Permissions.appSettingsIntent(context)) },
        )
    }
}

private fun Context.openAllFilesSettings() {
    try {
        startActivity(Permissions.allFilesIntent(this))
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}
