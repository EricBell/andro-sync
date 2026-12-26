package com.localgallery.data.local

/**
 * The type to give Android when creating [displayName]. Android renames a new file whose type does not fit its
 * extension (`clip.MOV` as `video/mp4` becomes `clip.MOV.mp4`), so when the extension names another type of the same
 * kind, that one is used. The name and the bytes stay as they are. [typeOf] is the system's extension table.
 */
fun matchingMimeType(displayName: String, recorded: String, typeOf: (extension: String) -> String?): String {
    val extension = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    val fromName = if (extension.isEmpty()) null else typeOf(extension)
    return if (fromName != null && fromName.substringBefore('/') == recorded.substringBefore('/')) fromName else recorded
}
