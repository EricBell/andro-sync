package com.localgallery.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.sync.LogEntry
import com.localgallery.sync.LogLevel
import com.localgallery.sync.NameConflict
import com.localgallery.sync.conflictFor
import com.localgallery.sync.SyncLog
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What sync did and why anything was skipped, newest first. Read-only; Copy puts exactly this text on the clipboard. */
@Composable
fun SyncLogScreen(
    entries: List<LogEntry>,
    bottomInset: Dp,
    onBack: () -> Unit,
    conflicts: List<NameConflict>,
    onOpenConflict: (NameConflict) -> Unit,
    onOpenConflicts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var problemsOnly by rememberSaveable { mutableStateOf(false) }
    val shown = remember(entries, problemsOnly) {
        entries.filter { !problemsOnly || it.level != LogLevel.INFO }.asReversed()
    }
    val format = remember { SimpleDateFormat("MMM d HH:mm:ss", Locale.getDefault()) }
    val clipboard = LocalClipboardManager.current
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Row(Modifier.padding(start = 4.dp, top = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("Sync log", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(
                enabled = shown.isNotEmpty(),
                onClick = {
                    val text = SyncLog.text(shown.asReversed()) { format.format(Date(it)) }
                    clipboard.setText(AnnotatedString(text))
                },
            ) { Text("Copy") }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = problemsOnly, onCheckedChange = { problemsOnly = it })
            Text("Problems only", fontSize = 14.sp)
        }
        if (conflicts.isNotEmpty()) {
            TextButton(onClick = onOpenConflicts, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text("${conflicts.size} name ${if (conflicts.size == 1) "conflict" else "conflicts"} to settle")
            }
        }
        if (shown.isEmpty()) {
            Text(
                if (problemsOnly) "No problems recorded." else "Nothing logged yet. Entries appear here as syncs run.",
                color = GalleryColors.Dim,
                fontSize = 14.sp,
                modifier = Modifier.padding(16.dp),
            )
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomInset),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(shown) { entry ->
                val conflict = conflictFor(entry.message, conflicts)
                Column(if (conflict != null) Modifier.fillMaxWidth().clickable { onOpenConflict(conflict) } else Modifier) {
                    Text(
                        "${format.format(Date(entry.atMillis))}  ${entry.level.name}",
                        fontSize = 11.sp,
                        color = when (entry.level) {
                            LogLevel.INFO -> GalleryColors.Dim
                            LogLevel.WARN -> GalleryColors.Warn
                            LogLevel.ERROR -> GalleryColors.Error
                        },
                    )
                    Text(entry.message, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    if (conflict != null) {
                        Text(
                            "Tap to compare the two files",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary,
                            textDecoration = TextDecoration.Underline,
                        )
                    }
                }
            }
        }
    }
}
