package com.localgallery.ui.folders

import com.localgallery.data.Album
import com.localgallery.data.prefs.AlbumSort

/** The albums in the order the Albums tab shows them. Ties fall back to the folder path, so the order is stable. */
fun sortAlbums(albums: List<Album>, sort: AlbumSort): List<Album> {
    val byName = Comparator<Album> { a, b -> compareNames(a.name, b.name) }
    val primary = when (sort) {
        AlbumSort.NAME -> byName
        AlbumSort.CREATED -> compareByDescending<Album> { it.createdMillis }.then(byName)
    }
    return albums.sortedWith(primary.thenBy { it.relativePath })
}

/** Ignores case and compares runs of digits as numbers, so "Trip 2" comes before "Trip 10". */
fun compareNames(a: String, b: String): Int {
    val left = chunks(a)
    val right = chunks(b)
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]
        val y = right[i]
        val result = if (x.first().isDigit() && y.first().isDigit()) {
            val n = x.trimStart('0')
            val m = y.trimStart('0')
            if (n.length != m.length) n.length - m.length else n.compareTo(m)
        } else {
            x.compareTo(y, ignoreCase = true)
        }
        if (result != 0) return result
    }
    return left.size - right.size
}

private val CHUNK = Regex("\\d+|\\D+")

private fun chunks(text: String): List<String> = CHUNK.findAll(text).map { it.value }.toList()

/** Position of the first album whose name starts with [query], or -1 if none does or nothing was typed. */
fun jumpIndex(albums: List<Album>, query: String): Int {
    val prefix = query.trimStart()
    if (prefix.isEmpty()) return -1
    return albums.indexOfFirst { it.name.startsWith(prefix, ignoreCase = true) }
}

/** For albums that share a name, the parent folder of each (keyed by path), to tell them apart. */
fun parentLabels(albums: List<Album>): Map<String, String> =
    albums.groupBy { it.name.lowercase() }
        .values
        .filter { it.size > 1 }
        .flatten()
        .associate { album ->
            val parent = album.relativePath.trimEnd('/').substringBeforeLast('/', missingDelimiterValue = "")
            album.relativePath to parent.ifEmpty { "Top level" }
        }
