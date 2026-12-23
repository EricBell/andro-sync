package com.localgallery.data.remote

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.HttpUrl
import org.w3c.dom.Element

/** Reads a WebDAV `PROPFIND` (Depth 1) answer into [NasEntry] items. Pure, so it is unit tested. */
internal object NasListing {
    private const val DAV = "DAV:"

    fun parse(xml: String, requestUrl: HttpUrl, base: HttpUrl, dirSegments: List<String>): List<NasEntry> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // The answer comes from the user's own NAS, but never expand external entities or DTDs anyway.
            // Not every XML parser (Android's included) knows every switch, so an unsupported one is simply skipped.
            disableIfSupported("http://apache.org/xml/features/disallow-doctype-decl", enable = true)
            disableIfSupported("http://xml.org/sax/features/external-general-entities", enable = false)
            disableIfSupported("http://xml.org/sax/features/external-parameter-entities", enable = false)
        }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        val baseSegments = base.pathSegments.filter { it.isNotEmpty() }
        val responses = document.getElementsByTagNameNS(DAV, "response")
        val entries = ArrayList<NasEntry>()
        for (i in 0 until responses.length) {
            val response = responses.item(i) as? Element ?: continue
            val href = response.getElementsByTagNameNS(DAV, "href").item(0)?.textContent?.trim() ?: continue
            val resolved = requestUrl.resolve(href) ?: continue
            val segments = resolved.pathSegments.filter { it.isNotEmpty() }
            if (segments.size <= baseSegments.size || segments.take(baseSegments.size) != baseSegments) continue
            val relative = segments.drop(baseSegments.size)
            if (relative == dirSegments) continue // the folder itself
            if (relative.size != dirSegments.size + 1 || relative.take(dirSegments.size) != dirSegments) continue
            val isDirectory = response.getElementsByTagNameNS(DAV, "collection").length > 0 || href.endsWith("/")
            val size = response.getElementsByTagNameNS(DAV, "getcontentlength").item(0)?.textContent?.trim()?.toLongOrNull() ?: -1L
            entries += NasEntry(relative.joinToString("/") + if (isDirectory) "/" else "", isDirectory, size)
        }
        return entries
    }

    private fun DocumentBuilderFactory.disableIfSupported(feature: String, enable: Boolean) {
        try {
            setFeature(feature, enable)
        } catch (e: javax.xml.parsers.ParserConfigurationException) {
            // This parser does not have that switch; nothing to do.
        }
    }
}
