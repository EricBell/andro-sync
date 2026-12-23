package com.localgallery.data.remote

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Result of checking what the user typed into the URL field. */
sealed interface NasUrlCheck {
    /** [url] is normalised (trimmed, trailing slash). [warning] is advice, not an error. */
    data class Valid(val url: HttpUrl, val warning: String? = null) : NasUrlCheck
    data class Invalid(val reason: String) : NasUrlCheck
}

object NasUrl {
    fun check(input: String): NasUrlCheck {
        val text = input.trim()
        if (text.isEmpty()) return NasUrlCheck.Invalid("Enter the NAS address.")
        if (!text.startsWith("http://", ignoreCase = true) && !text.startsWith("https://", ignoreCase = true)) {
            return NasUrlCheck.Invalid("The address must start with https:// (or http://).")
        }
        val parsed = text.toHttpUrlOrNull() ?: return NasUrlCheck.Invalid("That is not a valid address.")
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return NasUrlCheck.Invalid("Don't put the user name or password in the address; use the fields below.")
        }
        if (parsed.query != null || parsed.fragment != null) {
            return NasUrlCheck.Invalid("Remove everything after ? or # from the address.")
        }
        if (parsed.pathSegments.any { it == ".." }) return NasUrlCheck.Invalid("The address must not contain \"..\".")
        val withSlash = if (parsed.encodedPath.endsWith("/")) parsed else {
            parsed.newBuilder().encodedPath(parsed.encodedPath + "/").build()
        }
        val warning = if (withSlash.pathSegments.all { it.isEmpty() }) {
            "No folder in the address. Add your shared folder, e.g. ${withSlash.scheme}://${withSlash.host}:${withSlash.port}/YourShare/"
        } else {
            null
        }
        return NasUrlCheck.Valid(withSlash, warning)
    }
}

/** Relative-path rules shared by every [NasClient] call. */
internal object NasPaths {
    /** Splits `a/b/c.jpg` (or `a/b/`) into segments, rejecting anything that could escape the sync root. */
    fun segments(relativePath: String): List<String>? {
        if (relativePath.isEmpty() || relativePath.startsWith("/") || relativePath.contains('\\')) return null
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." || it.any(Char::isISOControl) }) return null
        return parts
    }
}
