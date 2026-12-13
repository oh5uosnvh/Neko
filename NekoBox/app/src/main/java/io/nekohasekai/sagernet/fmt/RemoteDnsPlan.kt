package io.nekohasekai.sagernet.fmt

import moe.matsuri.nb4a.SingBoxDnsServerParser
import moe.matsuri.nb4a.SingBoxOptions.DNSServerOptions

/** Keep one stable target for DNS rules and dns.final, even with multiple upstreams. */
internal fun buildRemoteDnsServers(
    settings: String,
    proxyTag: String,
    forExport: Boolean,
    warn: (String) -> Unit,
): List<DNSServerOptions> {
    val addresses = settings.lineSequence().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith('#') }.distinct().toList()
    require(addresses.isNotEmpty()) { "No remote DNS, check your settings!" }
    // Export uses the primary only because upstream sing-box has no fallback transport.
    val members = (if (forExport) addresses.take(1) else addresses).mapIndexedNotNull { index, address ->
        val endpoint = try {
            SingBoxDnsServerParser.parse(
                rawAddress = address,
                tag = "dns-remote-${index + 1}",
                defaultDetour = proxyTag,
                domainResolver = "dns-direct",
            )
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: java.net.URISyntaxException) {
            null
        }
        if (endpoint == null) {
            // URLs can contain credentials. A malformed backup used to be ignored.
            if (index == 0) throw IllegalArgumentException("Invalid remote DNS endpoint #1")
            warn("Skipping invalid remote DNS endpoint #${index + 1}")
        }
        endpoint
    }
    if (members.size == 1) return members.onEach { it.tag = "dns-remote" }
    return members + DNSServerOptions().apply {
        type = "fallback"
        tag = "dns-remote"
        servers = members.map { it.tag }
    }
}
