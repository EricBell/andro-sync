package com.localgallery.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object GalleryColors {
    val Accent = Color(0xFF3E91FF)
    val Pill = Color(0xF02C2C2E)
    val PillActive = Color(0x73787878)
    val Card = Color(0xFF1C1C1E)
    val CardHigh = Color(0xFF2A2A2D)
    val Dim = Color(0xFFA8A8A8)
    val Ok = Color(0xFF4CD98A)
    val Warn = Color(0xFFFFB020)
    val Error = Color(0xFFFF5D5D)
}

private val DarkScheme = darkColorScheme(
    primary = GalleryColors.Accent,
    onPrimary = Color.White,
    background = Color.Black,
    onBackground = Color.White,
    surface = GalleryColors.Card,
    onSurface = Color.White,
    surfaceVariant = GalleryColors.CardHigh,
    onSurfaceVariant = GalleryColors.Dim,
    surfaceContainer = GalleryColors.Card,
    surfaceContainerHigh = GalleryColors.CardHigh,
    error = GalleryColors.Error,
)

/** The gallery is always dark, like the Samsung Gallery it mirrors (see mockup/index.html). */
@Composable
fun LocalGalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme) {
        // Without a Surface, text defaults to black (LocalContentColor) and vanishes on the black background.
        Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
            content()
        }
    }
}
