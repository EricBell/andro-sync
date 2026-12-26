package com.localgallery.ui.conflicts

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.MediaItem
import com.localgallery.data.local.MediaMetadata
import com.localgallery.sync.ConflictChoice
import com.localgallery.sync.NameConflict
import com.localgallery.ui.compare.VideoPane
import com.localgallery.ui.compare.blockTouches
import com.localgallery.ui.details.metadataLines
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.gallery.formatDuration
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

@Composable
private fun Screen(title: String, onBack: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    BackHandler(onBack = onBack)
    Column(modifier.fillMaxSize().background(Color.Black).blockTouches().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }
}

@Composable
fun ConflictListScreen(conflicts: List<NameConflict>, onBack: () -> Unit, onOpen: (NameConflict) -> Unit, modifier: Modifier = Modifier) {
    Screen("Name conflicts", onBack, modifier) {
        Text(
            if (conflicts.isEmpty()) {
                "None open. They are found when a sync runs."
            } else {
                "A file here and a different file on the NAS want the same name. Until settled, sync skips them, and " +
                    "the file on this device may not be backed up."
            },
            color = GalleryColors.Dim,
            fontSize = 14.sp,
        )
        conflicts.forEach { conflict ->
            Column(Modifier.fillMaxWidth().clickable { onOpen(conflict) }.padding(vertical = 6.dp)) {
                Text(conflict.displayName, fontSize = 16.sp)
                Text(conflict.relativePath, fontSize = 13.sp, color = GalleryColors.Dim)
            }
        }
    }
}

/** Both files of one conflict, and the three ways to settle it. */
@Composable
fun ConflictScreen(
    state: OpenConflict,
    onBack: () -> Unit,
    onFetch: () -> Unit,
    onResolve: (ConflictChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirming by remember { mutableStateOf<ConflictChoice?>(null) }
    val context = LocalContext.current
    val sides = state.sides

    Screen(state.conflict.displayName, onBack, modifier) {
        Text(state.conflict.relativePath, fontSize = 13.sp, color = GalleryColors.Dim)
        state.message?.let { Text(it, color = if (state.done) GalleryColors.Ok else GalleryColors.Warn) }
        state.busy?.let {
            Text(it)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.verdict?.let { Text(it, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
        if (sides == null || state.done) return@Screen

        Heading("This device")
        val local = state.local
        if (local == null) {
            Text("The app can't see a file of this name on this device, so it can't change it.", color = GalleryColors.Dim)
        } else {
            Preview(local)
            Facts(local.sizeBytes, local.dateTakenMillis, local.durationMs, state.localMetadata)
        }

        Heading("NAS")
        val nas = state.nas
        if (nas != null) {
            Preview(nas)
            Facts(nas.sizeBytes, nas.dateTakenMillis, nas.durationMs, state.nasMetadata)
        } else if (sides.nasPath != null) {
            Facts(sides.nasSize, sides.nasItem?.dateTakenMillis ?: 0, 0, null)
            OutlinedButton(onClick = onFetch, enabled = state.busy == null) {
                Text("Show the NAS copy (${Formatter.formatFileSize(context, sides.nasSize)})")
            }
        }

        if (local != null) {
            val idle = state.busy == null
            Button(onClick = { onResolve(ConflictChoice.KEEP_BOTH) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                Text("Keep both (rename this device's)")
            }
            OutlinedButton(onClick = { confirming = ConflictChoice.KEEP_DEVICE }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                Text("Keep this device's")
            }
            if (sides.canKeepNas) {
                OutlinedButton(onClick = { confirming = ConflictChoice.KEEP_NAS }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                    Text("Keep the NAS one")
                }
            }
        }
    }

    confirming?.let { choice ->
        val (title, text) = if (choice == ConflictChoice.KEEP_DEVICE) {
            "Keep this device's file?" to
                "The NAS file moves to the NAS trash (you can restore it from Recently deleted) and this device's file " +
                "is uploaded in its place. Your other device will remove its copy of the NAS file at its next sync."
        } else {
            "Keep the NAS file?" to
                "This device's file is first copied into the NAS .trash folder, then removed from this device, and the " +
                "NAS file is downloaded. That copy is not listed in Recently deleted; to get it back, copy it out of " +
                ".trash/${state.conflict.relativePath} on the NAS."
        }
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(title) },
            text = { Text(text, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = null
                    onResolve(choice)
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun Preview(item: MediaItem) {
    var playing by remember(item.uri) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
        if (item.isVideo && playing) {
            VideoPane(item)
        } else {
            MediaImage(
                uri = item.uri,
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().clickable(enabled = item.isVideo) { playing = true },
            )
            if (item.isVideo) Icon(GalleryIcons.Play, contentDescription = "Play", tint = Color.White)
        }
    }
}

@Composable
private fun Facts(sizeBytes: Long, takenMillis: Long, durationMs: Long, metadata: MediaMetadata?) {
    val context = LocalContext.current
    Column {
        Text(
            listOfNotNull(
                Formatter.formatFileSize(context, sizeBytes),
                if (takenMillis > 0) {
                    DateUtils.formatDateTime(
                        context,
                        takenMillis,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR,
                    )
                } else {
                    null
                },
                if (durationMs > 0) formatDuration(durationMs) else null,
            ).joinToString(" · "),
            fontSize = 14.sp,
        )
        metadata?.let { m -> metadataLines(m).forEach { Text("${it.label}: ${it.value}", fontSize = 13.sp, color = GalleryColors.Dim) } }
    }
}
