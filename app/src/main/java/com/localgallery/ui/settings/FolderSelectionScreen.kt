package com.localgallery.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons

@Composable
fun FolderSelectionScreen(
    options: List<FolderOption>,
    nasState: NasFolderState,
    onLoadNasFolders: () -> Unit,
    onSelectAllNas: () -> Unit,
    bottomInset: Dp,
    onBack: () -> Unit,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { onLoadNasFolders() }
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Row(Modifier.padding(start = 4.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("Folders to sync", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "Only photos and videos in the folders you tick are copied to and from the NAS. A folder includes its " +
                "subfolders. Unticking a folder stops syncing it; nothing is deleted. Sync runs next time you open " +
                "the app or pull to refresh.",
            color = GalleryColors.Dim,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        val nasNote = if (nasState.loading) "Looking for folders on your NAS..." else nasState.note
        if (nasNote != null) {
            Text(nasNote, color = GalleryColors.Dim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (!nasState.folders.isNullOrEmpty()) {
            TextButton(onClick = onSelectAllNas, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text("Select all NAS folders")
            }
        }
        if (options.isEmpty()) {
            Text("No folders found yet.", color = GalleryColors.Dim, modifier = Modifier.padding(16.dp))
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomInset),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(options, key = { it.path + it.isGroup }) { option ->
                Surface(shape = RoundedCornerShape(18.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.clickable(enabled = !option.coveredByParent) { onToggle(option.path) }
                            .padding(start = 8.dp, top = 6.dp, end = 16.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = option.checked, enabled = !option.coveredByParent, onCheckedChange = { onToggle(option.path) })
                        Column(Modifier.weight(1f)) {
                            Text(option.name, fontSize = 16.sp)
                            Text(
                                when {
                                    option.coveredByParent -> "${option.path} - included by a selected parent folder"
                                    else -> option.path
                                },
                                fontSize = 12.sp,
                                color = GalleryColors.Dim,
                            )
                        }
                        Text(option.countLabel, fontSize = 14.sp, color = GalleryColors.Dim, textAlign = TextAlign.End)
                    }
                }
            }
        }
    }
}
