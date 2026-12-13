package io.nekohasekai.sagernet.widget

/** Width-based end elision of the server only; the complete port is never elided. */
internal object ServerPortTextPolicy {
    fun fit(endpoint: String, width: Float, measure: (String) -> Float): String {
        if (endpoint.isEmpty() || measure(endpoint) <= width) return endpoint
        val split = endpoint.lastIndexOf(':')
        val port = endpoint.substring(split + 1)
        if (split <= 0 || port.isEmpty() || !port.all { it in '0'..'9' }) {
            return shorten(endpoint, "", width, measure)
        }
        val server = endpoint.substring(0, split)
        // An unbracketed IPv6 literal is ambiguous; do not interpret its last group as a port.
        if (server.contains(':') && !server.startsWith('[')) return shorten(endpoint, "", width, measure)
        val bracketed = server.startsWith('[') && server.endsWith(']')
        val prefix = if (bracketed) "[" else ""
        val host = if (bracketed) server.substring(1, server.length - 1) else server
        val suffix = if (bracketed) "]:$port" else ":$port"
        return prefix + shorten(host, suffix, (width - measure(prefix)).coerceAtLeast(0f), measure)
    }

    private fun shorten(host: String, suffix: String, width: Float, measure: (String) -> Float): String {
        val ellipsis = "…"
        if (measure(ellipsis + suffix) > width) return suffix
        var low = 0
        var high = host.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (measure(host.take(mid) + ellipsis + suffix) <= width) low = mid else high = mid - 1
        }
        // Avoid bisecting a surrogate pair for internationalized server names.
        if (low > 0 && host[low - 1].isHighSurrogate()) low--
        return host.take(low) + ellipsis + suffix
    }
}
