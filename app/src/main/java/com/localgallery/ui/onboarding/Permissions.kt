package com.localgallery.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Snapshot of what the user has granted. */
data class PermissionStatus(
    val media: Boolean,
    val location: Boolean,
    val allFiles: Boolean,
)

object Permissions {
    /** Android 13+ split storage access by type; older versions use one permission for both. */
    val media: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    const val LOCATION = Manifest.permission.ACCESS_MEDIA_LOCATION

    /** All Files Access only exists as a user-facing switch from Android 11. */
    val allFilesApplicable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun read(context: Context): PermissionStatus = PermissionStatus(
        media = media.all { granted(context, it) },
        location = granted(context, LOCATION),
        allFiles = allFilesApplicable && Environment.isExternalStorageManager(),
    )

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun appSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    fun allFilesIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
}
