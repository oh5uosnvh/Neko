package io.nekohasekai.sagernet.widget

import org.junit.Assert.*
import org.junit.Test

class CompactCardTextPolicyTest {
    private fun fit(text: String, width: Int) = ServerPortTextPolicy.fit(text, width.toFloat()) { it.length.toFloat() }

    @Test fun addressUsesAvailableWidthNotFixedCharacterLimitAndPreservesPort() {
        val endpoint = "very-long-server.example:65535"
        assertEquals(endpoint, fit(endpoint, 100))
        for (width in 8..endpoint.length) {
            val result = fit(endpoint, width)
            assertTrue(result.endsWith(":65535"))
            assertTrue(result.length <= width)
            if (width < endpoint.length) assertTrue(result.contains("…"))
        }
        assertEquals("ver…:65535", fit(endpoint, 10))
        assertEquals("x:443", fit("x:443", 5))
    }

    @Test fun ipv6BracketsAndCompletePortSurviveHostTailElision() {
        val endpoint = "[2001:db8:1234:5678::abcd]:8443"
        assertEquals(endpoint, fit(endpoint, 100))
        assertEquals("[2001:d…]:8443", fit(endpoint, 14))
        for (width in 9..25) {
            val result = fit(endpoint, width)
            assertTrue(result.startsWith("["))
            assertTrue(result.endsWith("]:8443"))
            assertTrue(result.length <= width)
        }
    }

    @Test fun resizingRestoresFullAddressAndNonEndpointsDoNotGainFakePorts() {
        val endpoint = "long.example.org:443"
        assertNotEquals(endpoint, fit(endpoint, 12))
        assertEquals(endpoint, fit(endpoint, 80))
        assertEquals("", fit("", 0))
        assertEquals("2001…", fit("2001:db8::abcd", 5))
        assertEquals("exam…", fit("example.org", 5))
    }

    @Test fun dualColumnUsesExactlyPre26ProtocolAbbreviations() {
        assertEquals("SS", TwoColumnProtocolLabel.display("Shadowsocks", true))
        assertEquals("SSR", TwoColumnProtocolLabel.display("ShadowsocksR", true))
        assertEquals("Shadowsocks", TwoColumnProtocolLabel.display("Shadowsocks", false))
        for (label in listOf("VLESS", "Hysteria2", "WireGuard", "Trojan", "XHTTP")) {
            assertEquals(label, TwoColumnProtocolLabel.display(label, true))
            assertEquals(label, TwoColumnProtocolLabel.display(label, false))
        }
    }
}
