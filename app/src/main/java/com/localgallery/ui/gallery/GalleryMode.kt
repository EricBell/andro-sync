package com.localgallery.ui.gallery

/** What the selection bar can do with the chosen items. */
enum class SelectionActionKind { SHARE, MOVE, DELETE, DETAILS, COMPARE, CHECK_DUPLICATES }

/** What the Pictures tab is being used for. Each mode offers only its own actions; the first one is the default. */
enum class GalleryMode(val label: String, val actions: List<SelectionActionKind>) {
    MANAGE("Manage", listOf(SelectionActionKind.MOVE, SelectionActionKind.DELETE, SelectionActionKind.DETAILS, SelectionActionKind.CHECK_DUPLICATES)),
    COMPARE("Compare", listOf(SelectionActionKind.COMPARE, SelectionActionKind.DETAILS, SelectionActionKind.CHECK_DUPLICATES)),
    SHARE("Share", listOf(SelectionActionKind.SHARE, SelectionActionKind.DETAILS)),
}
