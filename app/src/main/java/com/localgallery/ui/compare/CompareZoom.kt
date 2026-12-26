package com.localgallery.ui.compare

private const val MAX_ZOOM = 6f

/** How far one pane is zoomed and panned, in pixels from the centre. */
data class Zoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    val isZoomed: Boolean get() = scale > 1.01f

    /** Applies a pinch and drag within a pane of [width] by [height], never panning past the picture's edge. */
    fun gesture(zoomBy: Float, panX: Float, panY: Float, width: Int, height: Int): Zoom {
        val next = (scale * zoomBy).coerceIn(1f, MAX_ZOOM)
        if (next <= 1.01f) return Zoom()
        val maxX = width * (next - 1f) / 2f
        val maxY = height * (next - 1f) / 2f
        return Zoom(next, (x + panX).coerceIn(-maxX, maxX), (y + panY).coerceIn(-maxY, maxY))
    }
}

/** Gives [zoom] to the pane [key], or to every pane in [keys] while they are linked. */
fun applyZoom(zooms: Map<String, Zoom>, keys: List<String>, key: String, zoom: Zoom, linked: Boolean): Map<String, Zoom> =
    if (linked) keys.associateWith { zoom } else zooms + (key to zoom)
