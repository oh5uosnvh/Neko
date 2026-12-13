package io.nekohasekai.sagernet.ui

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ClipboardHttpImport(val link: String, val canBeHttpNode: Boolean) {
    companion object {
        fun from(text: String): ClipboardHttpImport? {
            val link = text.trim()
            if (link.any(Char::isWhitespace)) return null
            if (!link.startsWith("http://", true) && !link.startsWith("https://", true)) return null
            val url = link.toHttpUrlOrNull() ?: return null
            // The HTTP node parser accepts only the root path. Treat ambiguous root URLs as a choice.
            return ClipboardHttpImport(link, url.encodedPath == "/")
        }
    }
}
