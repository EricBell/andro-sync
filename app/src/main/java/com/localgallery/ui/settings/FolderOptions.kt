package com.localgallery.ui.settings

import com.localgallery.data.Album
import com.localgallery.sync.SyncScope

/** One row in "Folders to sync". */
data class FolderOption(
    val path: String,
    val name: String,
    val itemCount: Int,
    /** True when this folder is, or sits inside, a selected folder. */
    val checked: Boolean,
    /** True when it is only checked because a parent folder is selected, so it cannot be unticked on its own. */
    val coveredByParent: Boolean,
    /** True for a parent entry that stands for all its subfolders. */
    val isGroup: Boolean,
    /** Files the NAS has here, or null when the NAS list is not available. [itemCount] is this device's. */
    val nasCount: Int? = null,
) {
    /** Where the folder is and how many files it has there. */
    val countLabel: String
        get() {
            val nas = nasCount ?: return "$itemCount"
            return when {
                itemCount > 0 && nas > 0 -> "$itemCount on device\n$nas on NAS"
                nas > 0 -> "$nas on NAS"
                itemCount > 0 -> "$itemCount on device"
                else -> "0"
            }
        }
}

/**
 * Builds the picker rows from the device's folders and, when known, the NAS's. Each folder appears once. A top-level folder that holds two or
 * more subfolders (for example `Pictures/` holding `Screenshots/` and `Trips/`) also gets one entry for the whole
 * tree, because selecting a folder includes its subfolders. Pure, so it is unit tested.
 */
object FolderOptions {

    fun build(albums: List<Album>, selected: Set<String>, nasFolders: Map<String, Int>? = null): List<FolderOption> {
        val chosen = selected.map(SyncScope::normalize).filter { it.isNotEmpty() }.toSet()
        val counts = HashMap<String, Int>()
        val names = HashMap<String, String>()
        for (album in albums) {
            val path = SyncScope.normalize(album.relativePath)
            counts[path] = (counts[path] ?: 0) + album.itemCount
            names[path] = album.name
        }
        val nasCounts = HashMap<String, Int>()
        for ((folder, count) in nasFolders.orEmpty()) {
            val path = SyncScope.normalize(folder)
            if (path.isEmpty()) continue
            nasCounts[path] = (nasCounts[path] ?: 0) + count
            counts.putIfAbsent(path, 0)
            names.putIfAbsent(path, lastName(path))
        }
        val groupRoots = counts.keys
            .filter { it.count { c -> c == '/' } >= 2 }
            .groupBy { it.substringBefore('/') + "/" }
            .filterValues { it.size >= 2 }
            .keys
            .filter { it !in counts }

        // A saved folder that is empty right now (or whose photos moved) must stay visible so it can be unticked.
        for (path in chosen) if (path !in counts && path !in groupRoots) {
            counts[path] = 0
            names[path] = lastName(path)
        }

        val rows = ArrayList<FolderOption>()
        for (root in groupRoots) {
            val total = counts.filterKeys { it.startsWith(root) }.values.sum()
            val nasTotal = nasFolders?.let { nasCounts.filterKeys { it.startsWith(root) }.values.sum() }
            rows += option(root, "$root (all subfolders)", total, chosen, isGroup = true).copy(nasCount = nasTotal)
        }
        for ((path, count) in counts) {
            val nasCount = nasFolders?.let { nasCounts[path] ?: 0 }
            rows += option(path, names.getValue(path), count, chosen, isGroup = false).copy(nasCount = nasCount)
        }
        return rows.sortedWith(compareBy({ it.path.substringBefore('/').lowercase() }, { !it.isGroup }, { it.path.lowercase() }))
    }

    private fun lastName(path: String) = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

    /** True when there is something listed and all of it is ticked, so the button offers "Clear all". */
    fun allSelected(rows: List<FolderOption>): Boolean = rows.isNotEmpty() && rows.all { it.checked }

    /** The selection after "Select all": folders already covered by another ticked one are dropped. */
    fun selectAll(selected: Set<String>, folders: Collection<String>): Set<String> {
        val all = (selected + folders).map(SyncScope::normalize).filter { it.isNotEmpty() }.toSet()
        return all.filter { path -> all.none { it != path && path.startsWith(it) } }.toSet()
    }

    private fun option(path: String, name: String, count: Int, chosen: Set<String>, isGroup: Boolean): FolderOption {
        val own = path in chosen
        val parent = chosen.any { it != path && path.startsWith(it) }
        return FolderOption(path, name, count, checked = own || parent, coveredByParent = parent && !own, isGroup = isGroup)
    }

    /** The new selection after the user ticks or unticks [path]. Ticking a folder drops redundant subfolder entries. */
    fun toggle(selected: Set<String>, path: String): Set<String> {
        val chosen = selected.map(SyncScope::normalize).filter { it.isNotEmpty() }.toMutableSet()
        val target = SyncScope.normalize(path)
        return if (target in chosen) {
            chosen - target
        } else {
            chosen.removeAll { it.startsWith(target) }
            chosen + target
        }
    }
}
