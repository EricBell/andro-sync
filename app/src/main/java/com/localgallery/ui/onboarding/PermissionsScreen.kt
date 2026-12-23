package com.localgallery.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

/** First-launch permissions screen (see the "Welcome to Gallery" screen in the mockup; the app itself is named Syncing-Gallery). */
@Composable
fun PermissionsScreen(
    status: PermissionStatus,
    mediaDenied: Boolean,
    onAllowMedia: () -> Unit,
    onAllowLocation: () -> Unit,
    onOpenAllFiles: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
    ) {
        Spacer(Modifier.height(40.dp))
        Text("Welcome to Syncing-Gallery", fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
        Text(
            "Your photos stay on this device. When you're home, they sync with your NAS and your other devices.",
            color = GalleryColors.Dim,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 8.dp, bottom = 26.dp),
        )

        PermissionRow(
            icon = GalleryIcons.Pictures,
            title = "Photos and videos",
            subtitle = if (status.mediaAccess == MediaAccess.LIMITED) {
                "Only selected photos are allowed, so most of your library is hidden. Open Settings > Permissions > Photos and videos and choose Allow all."
            } else if (mediaDenied && !status.media) {
                "Access was denied. Open Settings > Permissions > Photos and videos and choose Allow all."
            } else {
                "Required to show and organise your library. Choose \"Allow all\" so every photo appears."
            },
            granted = status.media,
            actionLabel = if (mediaDenied || status.mediaAccess == MediaAccess.LIMITED) "Settings" else "Allow",
            onAction = if (mediaDenied || status.mediaAccess == MediaAccess.LIMITED) onOpenAppSettings else onAllowMedia,
        )
        PermissionRow(
            icon = GalleryIcons.Info,
            title = "Photo location",
            subtitle = "Optional. Keeps GPS info when files are synced.",
            granted = status.location,
            actionLabel = "Allow",
            onAction = onAllowLocation,
        )
        if (Permissions.allFilesApplicable) {
            PermissionRow(
                icon = GalleryIcons.Lock,
                title = "All files access",
                subtitle = "Optional. Lets deletes and moves from your NAS apply silently. You can grant it later.",
                granted = status.allFiles,
                actionLabel = "Open",
                onAction = onOpenAllFiles,
            )
        }

        Spacer(Modifier.height(24.dp))
        Button(onClick = onContinue, enabled = status.media, modifier = Modifier.fillMaxWidth()) {
            Text("Continue", modifier = Modifier.padding(vertical = 6.dp))
        }
        if (!status.media) {
            Text(
                if (status.mediaAccess == MediaAccess.LIMITED) "Allow access to all photos and videos to continue." else "Allow photo and video access to continue.",
                color = GalleryColors.Dim,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = GalleryColors.Card,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(14.dp), color = GalleryColors.CardHigh, modifier = Modifier.size(44.dp)) {
                Icon(icon, contentDescription = null, tint = GalleryColors.Accent, modifier = Modifier.padding(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(subtitle, fontSize = 13.sp, color = GalleryColors.Dim, modifier = Modifier.padding(top = 2.dp))
            }
            if (granted) {
                Text("Allowed", color = GalleryColors.Ok, fontSize = 13.sp)
            } else {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}
