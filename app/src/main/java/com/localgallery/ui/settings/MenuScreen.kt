package com.localgallery.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.localgallery.BuildConfig
import com.localgallery.ui.theme.GalleryColors

/** The Menu tab: the app version, then a scrolling list of cards for NAS, sync and permission settings. */
@Composable
fun MenuScreen(
    allFilesApplicable: Boolean,
    allFilesGranted: Boolean,
    nasSummary: String,
    onOpenNasSettings: () -> Unit,
    folderSummary: String,
    onOpenFolders: () -> Unit,
    checkNasBusy: Boolean,
    checkNasResult: String?,
    onCheckNas: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenSyncLog: () -> Unit,
    conflictCount: Int,
    onOpenConflicts: () -> Unit,
    onOpenAllFilesSettings: () -> Unit,
    /** Space the floating navigation bar and system bar take at the bottom; the cards scroll above it. */
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding().padding(start = 16.dp, top = 20.dp, end = 16.dp)) {
        Row(Modifier.padding(start = 2.dp, bottom = 16.dp)) {
            Text("Menu", fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.alignByBaseline())
            Text(
                "ver ${BuildConfig.VERSION_NAME}",
                fontSize = 13.sp,
                color = GalleryColors.Dim,
                modifier = Modifier.alignByBaseline().padding(start = 10.dp),
            )
        }
        Column(Modifier.weight(1f).fillMaxWidth().padding(bottom = bottomInset).verticalScroll(rememberScrollState())) {
            Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(
                    Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("NAS connection", fontSize = 16.sp)
                        Text(
                            nasSummary,
                            fontSize = 13.sp,
                            color = if (nasSummary == "Not set up") GalleryColors.Warn else GalleryColors.Dim,
                        )
                    }
                    TextButton(onClick = onOpenNasSettings) { Text("Set up") }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(
                    Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Folders to sync", fontSize = 16.sp)
                        Text(
                            folderSummary,
                            fontSize = 13.sp,
                            color = if (folderSummary.startsWith("None")) GalleryColors.Warn else GalleryColors.Dim,
                        )
                    }
                    TextButton(onClick = onOpenFolders) { Text("Choose") }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(
                    Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Check NAS", fontSize = 16.sp)
                        Text(
                            checkNasResult
                                ?: "Re-uploads files that went missing from the NAS. Never deletes anything.",
                            fontSize = 13.sp,
                            color = GalleryColors.Dim,
                        )
                    }
                    TextButton(onClick = onCheckNas, enabled = !checkNasBusy) { Text(if (checkNasBusy) "Checking" else "Check") }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(
                    Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Recently deleted", fontSize = 16.sp)
                        Text("Bring back photos from the NAS trash.", fontSize = 13.sp, color = GalleryColors.Dim)
                    }
                    TextButton(onClick = onOpenRecentlyDeleted) { Text("Open") }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(
                    Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Name conflicts", fontSize = 16.sp)
                        Text(
                            if (conflictCount == 0) "None open." else "$conflictCount to settle.",
                            fontSize = 13.sp,
                            color = if (conflictCount == 0) GalleryColors.Dim else GalleryColors.Warn,
                        )
                    }
                    TextButton(onClick = onOpenConflicts) { Text("Open") }
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(
                    Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Sync log", fontSize = 16.sp)
                        Text("What sync did, and why anything was skipped.", fontSize = 13.sp, color = GalleryColors.Dim)
                    }
                    TextButton(onClick = onOpenSyncLog) { Text("Open") }
                }
            }
            if (allFilesApplicable) {
                Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("All files access", fontSize = 16.sp)
                            Text(
                                if (allFilesGranted) "Granted" else "Not granted. Deletes will ask for confirmation.",
                                fontSize = 13.sp,
                                color = if (allFilesGranted) GalleryColors.Ok else GalleryColors.Warn,
                            )
                        }
                        TextButton(onClick = onOpenAllFilesSettings) { Text(if (allFilesGranted) "Manage" else "Grant") }
                    }
                }
            }
        }
    }
}
