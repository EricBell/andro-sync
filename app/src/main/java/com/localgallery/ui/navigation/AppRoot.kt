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
import com.localgallery.ui.gallery.GalleryViewModel
import com.localgallery.ui.onboarding.PermissionStatus
import com.localgallery.ui.onboarding.Permissions
import com.localgallery.ui.onboarding.PermissionsScreen

/**
 * Decides between the permissions screen and the gallery. Permission state is re-read every time the app
 * resumes, so granting access from system Settings is picked up automatically.
 */
@Composable
fun AppRoot(viewModel: GalleryViewModel, windowSizeClass: WindowSizeClass) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(Permissions.read(context)) }
    var mediaDenied by remember { mutableStateOf(false) }
    // Show onboarding on a fresh install even if everything is already granted? No: skip it when media is
    // already allowed, but always show it again if access is later revoked.
    var continued by rememberSaveable { mutableStateOf(status.media) }

    LifecycleResumeEffect(Unit) {
        status = Permissions.read(context)
        onPauseOrDispose { }
    }

    val mediaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        status = Permissions.read(context)
        mediaDenied = !status.media
    }
    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        status = Permissions.read(context)
    }

    LaunchedEffect(status.media) {
        if (status.media) viewModel.onMediaPermissionGranted()
    }

    if (!status.media || !continued) {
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
            windowSizeClass = windowSizeClass,
            allFilesGranted = status.allFiles,
            onOpenAllFilesSettings = { context.openAllFilesSettings() },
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
