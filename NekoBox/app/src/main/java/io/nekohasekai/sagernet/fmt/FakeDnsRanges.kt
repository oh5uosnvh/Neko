package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode

/** Shared by the DNS generator and Android VPN route setup. */
internal object FakeDnsRanges {
    fun ipv4(ipv6Mode: Int): String? = "198.18.0.0/15".takeUnless { ipv6Mode == IPv6Mode.ONLY }
    fun ipv6(ipv6Mode: Int): String? = "fc00::/18".takeUnless { ipv6Mode == IPv6Mode.DISABLE }

    fun lanBypassRoutes(ipv6Mode: Int, fakeDnsEnabled: Boolean): List<String> = buildList {
        // Preserve the existing IPv4 capture. Capture IPv6 ULA only while serving FakeIP there.
        ipv4(ipv6Mode)?.let { add(it) }
        if (fakeDnsEnabled) ipv6(ipv6Mode)?.let { add(it) }
    }
}
