package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode
import org.junit.Assert.*
import org.junit.Test

class ConnectionDnsPlanTest {
    @Test fun remoteFallbackRetainsProxyDetourAndHostnameBootstrap() {
        val servers = buildRemoteDnsServers("""
            # remote DNS
            https://resolver-a.example/dns-query
            https://resolver-a.example/dns-query
            tls://192.0.2.53:8853
        """.trimIndent(), "proxy", false, ::unexpectedWarning)
        assertEquals(listOf("dns-remote-1", "dns-remote-2", "dns-remote"), servers.map { it.tag })
        assertEquals(listOf("https", "tls", "fallback"), servers.map { it.type })
        assertEquals("dns-direct", servers[0].domain_resolver)
        assertNull(servers[1].domain_resolver)
        assertTrue(servers.take(2).all { it.detour == "proxy" })
        assertEquals(listOf("dns-remote-1", "dns-remote-2"), servers.last().servers)
    }

    @Test fun exportKeepsOnlyPrimaryAndExplicitDirectPreservesItsDetourSemantics() {
        val settings = "https+local://resolver.example/dns-query\n192.0.2.53"
        val exported = buildRemoteDnsServers(settings, "proxy", true, ::unexpectedWarning).single()
        assertEquals("dns-remote", exported.tag)
        assertNull(exported.detour)
        assertEquals("dns-direct", exported.domain_resolver)
        val runtime = buildRemoteDnsServers(settings, "proxy", false, ::unexpectedWarning)
        assertNull(runtime.first().detour)
        assertEquals("proxy", runtime[1].detour)
    }

    @Test fun malformedBackupDoesNotBreakPreviouslyValidPrimaryOrLeakInput() {
        val warnings = mutableListOf<String>()
        val malformed = "bogus://resolver.example/dns-query/fixture"
        val result = buildRemoteDnsServers("192.0.2.53\n$malformed", "proxy", false, warnings::add)
        assertEquals("dns-remote", result.single().tag)
        assertEquals(listOf("Skipping invalid remote DNS endpoint #2"), warnings)
        val error = assertThrows(IllegalArgumentException::class.java) {
            buildRemoteDnsServers(malformed, "proxy", false, ::unexpectedWarning)
        }
        assertEquals("Invalid remote DNS endpoint #1", error.message)
        assertNull(error.cause)
    }

    @Test fun lanBypassCapturesBothFakeIpPoolsWhenEnabled() {
        val v4 = "198.18.0.0/15"
        val v6 = "fc00::/18"
        assertEquals(listOf(v4, v6), FakeDnsRanges.lanBypassRoutes(IPv6Mode.ENABLE, true))
        assertEquals(listOf(v4, v6), FakeDnsRanges.lanBypassRoutes(IPv6Mode.PREFER, true))
        assertEquals(listOf(v6), FakeDnsRanges.lanBypassRoutes(IPv6Mode.ONLY, true))
        assertEquals(listOf(v4), FakeDnsRanges.lanBypassRoutes(IPv6Mode.DISABLE, true))
        assertEquals(listOf(v4), FakeDnsRanges.lanBypassRoutes(IPv6Mode.ENABLE, false))
        assertEquals(emptyList<String>(), FakeDnsRanges.lanBypassRoutes(IPv6Mode.ONLY, false))
    }

    private fun unexpectedWarning(message: String): Unit = error(message)
}
