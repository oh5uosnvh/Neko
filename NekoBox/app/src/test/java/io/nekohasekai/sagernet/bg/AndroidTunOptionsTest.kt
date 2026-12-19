package io.nekohasekai.sagernet.bg

import com.google.common.net.InetAddresses
import io.nekohasekai.sagernet.IPv6Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidTunOptionsTest {
    private val v4 = """["172.19.0.1/28"]"""
    private val v6 = """["fdfe:dcba:9876::1/126"]"""
    private fun wire(a: String = v4, b: String = v6, dns: String = "null", mtu: String = "1400") =
        """{"MTU":$mtu,"Inet4Address":$a,"Inet6Address":$b,"DNSServers":$dns}"""
    private fun parse(w: String, mode: Int = IPv6Mode.ENABLE) = AndroidTunOptions.parse(w, "{}", mode)
    private fun AndroidTunOptions.dns() = dnsServers.map(InetAddresses::toAddrString)
    private fun AndroidTunOptions.routes(bypass: Boolean, fake: Boolean) = routes(bypass, fake) { listOf("8.0.0.0/7") }

    @Test fun nativeDualStack() {
        // Native Options uses exported Go field names even for zero/default values.
        val options = parse(wire().dropLast(1) + """, "Name":"tun0", "GSO":false, "AutoRoute":false,
            "IPRoute2TableIndex":2022, "IPRoute2RuleIndex":9000, "IPRoute2AutoRedirectFallbackRuleIndex":32768,
            "AutoRedirectInputMark":8227, "AutoRedirectOutputMark":8228, "Inet4Gateway":"", "Inet6Gateway":"",
            "NetNs":"", "DNSMode":"", "AutoRedirectResetMark":8229, "AutoRedirectNFQueue":100,
            "ExcludeMPTCP":false, "EXP_ExternalConfiguration":false, "IncludeMACAddress":null, "ExcludeMACAddress":[],
            "IncludePackage":null, "Inet6RouteAddress":[], "InterfaceFinder":null, "FileDescriptor":0}""")
        assertEquals(1400, options.mtu)
        assertEquals(listOf("172.19.0.1/28", "fdfe:dcba:9876::1/126"),
            options.addresses.map { "${InetAddresses.toAddrString(it.address)}/${it.length}" })
        assertEquals(listOf("172.19.0.2", "fdfe:dcba:9876::2"), options.dns())
        assertEquals(listOf("0.0.0.0/0", "::/0"), options.routes(false, true))
        assertEquals(listOf("8.0.0.0/7", "2000::/3", "172.19.0.2/32", "fdfe:dcba:9876::2/128",
            "198.18.0.0/15", "fc00::/18"), options.routes(true, true))
    }

    @Test fun ipv4OnlyUsesFirstPrefixForDns() {
        val options = parse(wire("""["10.8.0.255/23","192.168.2.10/24"]""", "null", "[]", "9000"), IPv6Mode.DISABLE)
        assertEquals(9000, options.mtu)
        assertEquals(2, options.addresses.size)
        assertEquals(listOf("10.8.1.0"), options.dns())
        assertEquals(listOf("0.0.0.0/0"), options.routes(false, false))
        assertEquals(listOf("8.0.0.0/7", "10.8.1.0/32", "198.18.0.0/15"), options.routes(true, false))
    }

    @Test fun ipv6OnlyNeverCapturesIPv4() {
        for (mode in listOf(IPv6Mode.ONLY, IPv6Mode.PREFER)) {
            val options = parse(wire("[]", """["fd01::ff/112"]"""), mode)
            assertEquals(listOf("fd01::100"), options.dns())
            assertEquals(listOf("::/0"), options.routes(false, true))
            assertEquals(listOf("2000::/3", "fd01::100/128"), options.routes(true, false))
            assertEquals(listOf("2000::/3", "fd01::100/128", "fc00::/18"), options.routes(true, true))
        }
    }

    @Test fun explicitDnsHasExactHostRoutesInLanBypass() {
        val options = parse(wire(dns = """["192.168.1.53","fd01::53"]"""))
        assertEquals(listOf("192.168.1.53", "fd01::53"), options.dns())
        assertEquals(listOf("8.0.0.0/7", "2000::/3", "192.168.1.53/32", "fd01::53/128", "198.18.0.0/15"),
            options.routes(true, false))
    }

    @Test fun invalidInputsFailBeforeEstablish() {
        for (w in listOf("{}", "{", "null", wire() + "{}", wire("[]", "null"), wire("42"),
            wire("""["localhost/24"]"""), wire("""["::1/64"]"""), wire(b = """["::ffff:192.0.2.1/112"]"""),
            wire("""["10.0.0.1"]"""), wire("""["10.0.0.1/33"]"""), wire("""["10.0.0.1/32"]"""),
            wire("""["10.0.0.14/28"]"""), wire("""["10.0.0.15/28"]"""), wire(b = """["fd01::3/126"]"""),
            wire(mtu = "0"), wire(mtu = "-1"), wire(mtu = "65536"), wire(mtu = "1400.5"), wire(mtu = "\"1400\""),
            wire(dns = """["resolver.invalid"]"""), wire(dns = """["172.19.0.1"]"""), wire(dns = """["::"]"""),
            wire(b = "null", dns = """["fd00::53"]"""), wire(a = "null", dns = """["192.0.2.53"]"""))) {
            assertThrows(w, RuntimeException::class.java) { parse(w) }
        }
        for (mode in listOf(IPv6Mode.ONLY, IPv6Mode.DISABLE)) {
            assertThrows(IllegalArgumentException::class.java) { parse(wire(), mode) }
        }
    }

    @Test fun currentCoreDnsAddressControlsDnsAndHostRoutes() {
        val current = wire(dns = """["192.168.1.53","fd01::53"]""").replace("DNSServers", "DNSAddress")
        val options = parse(current.dropLast(1) + """, "DNSMode":"hijack"}""")
        assertEquals(listOf("192.168.1.53", "fd01::53"), options.dns())
        assertEquals(listOf("8.0.0.0/7", "2000::/3", "192.168.1.53/32", "fd01::53/128", "198.18.0.0/15"),
            options.routes(true, false))
        val disabled = wire().replace("DNSServers", "DNSAddress").dropLast(1) + """, "DNSMode":"disabled"}"""
        assertEquals(emptyList<String>(), parse(disabled).dns())
        assertThrows(IllegalArgumentException::class.java) {
            parse(current.dropLast(1) + """, "DNSServers":[]}""")
        }
    }

    @Test fun unsupportedPlatformAndPolicyAreRejected() {
        for (option in listOf("\"AutoRoute\":true", "\"StrictRoute\":true", "\"IncludePackage\":[\"app\"]",
            "\"Inet4RouteExcludeAddress\":[\"10.0.0.0/8\"]", "\"Inet6RouteAddress\":[\"::/0\"]",
            "\"Inet4Gateway\":\"10.0.0.1\"", "\"EXP_DisableDNSHijack\":true", "\"CustomRoute\":true")) {
            assertThrows(option, IllegalArgumentException::class.java) { parse(wire().dropLast(1) + ",$option}") }
        }
        for (platform in listOf("{", "null", "[]", """{"http_proxy":{"enabled":true}}""")) {
            assertThrows(RuntimeException::class.java) { AndroidTunOptions.parse(wire(), platform, IPv6Mode.ENABLE) }
        }
    }
}
