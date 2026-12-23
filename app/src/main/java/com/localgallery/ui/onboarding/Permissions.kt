package com.localgallery.ui.onboarding

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * How much of the media library this app can read. Android 14+ lets the user share only hand-picked photos
 * ([LIMITED]); in that mode the library looks empty or partial, so it is treated as "not granted" by onboarding.
 */
enum class MediaAccess { FULL, LIMITED, DENIED }

/**
 * Pure classification of the raw permission facts, so it can be unit tested without a device.
 *
 * On Android 14+ a limited grant can still report the full permissions as granted while the system silently
 * ignores them (their app-op is `ignore`), so the app-op result - not the permission flag - decides FULL.
 *
 * All Files Access lets MediaStore return the whole library whatever the photo permissions say, so it counts
 * as full access too (this app asks for it, and some phones are set up with only that).
 */
fun classifyMediaAccess(
    sdkInt: Int,
    fullPermissionsGranted: Boolean,
    fullOpsAllowed: Boolean,
    userSelectedGranted: Boolean,
    allFilesGranted: Boolean = false,
): MediaAccess = when {
    allFilesGranted -> MediaAccess.FULL
    sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
        if (fullPermissionsGranted) MediaAccess.FULL else MediaAccess.DENIED
    fullPermissionsGranted && fullOpsAllowed -> MediaAccess.FULL
    userSelectedGranted -> MediaAccess.LIMITED
    else -> MediaAccess.DENIED
}

/** Snapshot of what the user has granted. */
data class PermissionStatus(
    val mediaAccess: MediaAccess,
    val location: Boolean,
    val allFiles: Boolean,
) {
    /** True only for full access; limited access does not count as granted. */
    val media: Boolean get() = mediaAccess == MediaAccess.FULL
}

object Permissions {
    /** Android 13+ split storage access by type; older versions use one permission for both. */
    val media: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private const val OP_READ_MEDIA_IMAGES = "android:read_media_images"
    private const val OP_READ_MEDIA_VIDEO = "android:read_media_video"

    const val LOCATION = Manifest.permission.ACCESS_MEDIA_LOCATION

    /**
     * Android 17 (API 37) hides local-network devices from apps without this runtime permission: connections to
     * the NAS just hang. Older versions have no such check, so it only applies from 37.
     */
    const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    val localNetworkApplicable: Boolean get() = Build.VERSION.SDK_INT >= 37

    fun localNetworkGranted(context: Context): Boolean =
        !localNetworkApplicable ||
            ContextCompat.checkSelfPermission(context, LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** All Files Access only exists as a user-facing switch from Android 11. */
    val allFilesApplicable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun read(context: Context): PermissionStatus = PermissionStatus(
        mediaAccess = mediaAccess(context),
        location = granted(context, LOCATION),
        allFiles = allFilesApplicable && Environment.isExternalStorageManager(),
    )

    fun mediaAccess(context: Context): MediaAccess = classifyMediaAccess(
        sdkInt = Build.VERSION.SDK_INT,
        fullPermissionsGranted = media.all { granted(context, it) },
        fullOpsAllowed = fullOpsAllowed(context),
        userSelectedGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
        allFilesGranted = allFilesApplicable && Environment.isExternalStorageManager(),
    )

    /** App-ops are authoritative for what the system will actually let us read (Android 14+ only). */
    @Suppress("DEPRECATION") // unsafeCheckOpNoThrow is still the way to query our own op without noting a use
    private fun fullOpsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return true
        val uid = context.applicationInfo.uid
        // The OPSTR_ constants for these ops are not public API; the string names are what the system uses.
        return listOf(OP_READ_MEDIA_IMAGES, OP_READ_MEDIA_VIDEO).all { op ->
            val mode = ops.unsafeCheckOpNoThrow(op, uid, context.packageName)
            mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_FOREGROUND
        }
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun appSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    fun allFilesIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
}
