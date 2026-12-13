package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class LegacyRouteRuleSetsTest {
    @Test fun stariflyPrefixesAndExtensionsPreserveDomainVersusIpSets() {
        val site = "rssite:https://rules.example/app.json?revision=2"
        val ip = "rsip:https://rules.example/china.srs"
        val (domain, cidr) = LegacyRouteRuleSets.parse("$site, $ip\n$site")
        assertEquals("source", domain.format)
        assertFalse(domain.ip)
        assertEquals("binary", cidr.format)
        assertTrue(cidr.ip)
        assertNotEquals(domain.tag, cidr.tag)
        assertEquals(domain.tag, LegacyRouteRuleSets.parse(site).single().tag)
    }

    @Test fun invalidSourcesDoNotReachTheCore() {
        for (entry in listOf("rssite:file:///local.srs", "rsip:http://example.test/local.srs",
            "rsip:https://user:pass@example.test/local.srs", "https://example.test/local.srs")) {
            assertThrows(IllegalArgumentException::class.java) { LegacyRouteRuleSets.parse(entry) }
        }
    }
}
