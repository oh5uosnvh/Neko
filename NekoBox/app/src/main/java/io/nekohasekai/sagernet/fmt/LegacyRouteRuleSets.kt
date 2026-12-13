package io.nekohasekai.sagernet.fmt

import java.net.URI
import java.security.MessageDigest

internal object LegacyRouteRuleSets {
    data class Entry(val url: String, val ip: Boolean) {
        val format: String get() = if (URI(url).path.endsWith(".json", true)) "source" else "binary"
        val tag: String get() = "legacy-rs-" + MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray()).take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun parse(text: String): List<Entry> {
        require(text.length <= 16_384) { "Too many legacy rule set entries" }
        val entries = text.split(',', '\n', '\r').map(String::trim).filter(String::isNotEmpty)
        require(entries.size <= 64) { "Too many legacy rule set entries" }
        return entries.map { entry ->
            val ip = entry.startsWith("rsip:")
            require(ip || entry.startsWith("rssite:")) { "Unknown legacy rule set type" }
            val raw = entry.substringAfter(':').trim()
            val uri = runCatching { URI(raw) }.getOrNull()
            require(uri != null && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.fragment == null) { "Legacy rule set requires an HTTPS URL without embedded credentials" }
            Entry(raw, ip)
        }.distinct()
    }
}
