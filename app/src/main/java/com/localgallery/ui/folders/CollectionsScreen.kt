package com.localgallery.ui.folders

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.localgallery.ui.theme.GalleryColors

/** Placeholder: Favorites, Videos, Sync queue and Recycle bin arrive with later milestones. */
@Composable
fun CollectionsScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding().padding(start = 18.dp, top = 20.dp, end = 18.dp)) {
        Text("Collections", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(
            "Favorites, videos, the sync queue and the recycle bin will appear here in a later milestone.",
            color = GalleryColors.Dim,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}
