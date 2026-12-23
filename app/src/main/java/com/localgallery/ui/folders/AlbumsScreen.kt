package com.localgallery.ui.folders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.Album
import com.localgallery.ui.gallery.MediaImage
import com.localgallery.ui.theme.GalleryColors

/** The Albums tab: one cover per device folder. Tapping an album filters the Pictures grid to it. */
@Composable
fun AlbumsScreen(
    albums: List<Album>,
    columns: Int,
    bottomInset: Dp,
    onOpenAlbum: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Text(
            "Albums",
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 18.dp, top = 20.dp, bottom = 16.dp),
        )
        if (albums.isEmpty()) {
            Text("No albums yet", color = GalleryColors.Dim, modifier = Modifier.padding(horizontal = 18.dp))
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomInset),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(albums, key = { it.relativePath }) { album ->
                    Column(Modifier.clickable { onOpenAlbum(album) }) {
                        MediaImage(
                            uri = album.cover.uri,
                            contentDescription = null,
                            modifier = Modifier.aspectRatio(1f).clip(RoundedCornerShape(20.dp)),
                        )
                        Text(album.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                        Text("${album.itemCount}", fontSize = 13.sp, color = GalleryColors.Dim)
                    }
                }
            }
        }
    }
}
