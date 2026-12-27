package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AddressReportTest {
    @Test fun selfFallbackAcceptsEitherProvider() = runTest {
        val urls = mutableListOf<String>()
        val report = lookupAddressReport(null) { url, _ -> urls += url; """{"ip":"9.9.9.9"}""" }
        assertEquals("9.9.9.9", report?.ip)
        assertNull(lookupAddressReport(null) { url, _ -> urls += url; null })
        assertTrue(urls.isNotEmpty())
        assertTrue(urls.all { it.startsWith("https://") })
        assertTrue(urls.any { it.startsWith("https://ipx.al/") })
        assertTrue(urls.any { it.startsWith("https://ipinfo.io/") })
    }

    @Test fun targetOnlyContactsAttributionProvidersAndNeverSendsPrivateAddresses() = runTest {
        val urls = mutableListOf<String>()
        for (ip in listOf("bad target", "192.168.1.1", "::1")) {
            assertNull(lookupAddressReport(ip) { url, _ -> urls += url; null })
        }
        assertTrue(urls.isEmpty())
        val report = lookupAddressReport("8.8.8.8") { url, _ ->
            urls += url
            when (url) {
                "https://ipx.al/8.8.8.8/json" -> """{"ip":"9.9.9.9"}""" // Reject a wrong echo.
                "https://get.geojs.io/v1/ip/geo/8.8.8.8.json" -> null
                "https://ipwho.is/8.8.8.8" -> """{"success":true,"ip":"8.8.8.8","country_code":"US"}"""
                else -> error("Unexpected request: $url")
            }
        }
        val recorded = urls.toSet()
        val ip = "8.8.8.8"
        assertTrue(recorded.contains("https://get.geojs.io/v1/ip/geo/$ip.json"))
        assertTrue(recorded.contains("https://ipx.al/$ip/json"))
        assertTrue(recorded.contains("https://ipinfo.io/$ip/json"))
        assertTrue(recorded.contains("https://ipwho.is/$ip"))
        assertEquals("8.8.8.8", report?.ip)
        assertEquals("US", report?.country)
    }

    @Test fun compactEntryUsesPublicTargetAndValidatesGeoJsEcho() = runTest {
        val ip = "2001:4860:4860::8888"
        val body = """{"ip":"2001:4860:4860:0:0:0:0:8888","country_code":"US","asn":15169,"organization_name":"Google LLC"}"""
        val report = lookupAddressReport(ip, compact = true) { url, _ ->
            when {
                url == "https://get.geojs.io/v1/ip/geo/$ip.json" -> body
                else -> null
            }
        }
        assertEquals("AS15169", report?.asn)
        assertEquals("Google LLC", report?.org)
        assertNull(AddressReport.parseGeoJs(body, "1.1.1.1"))
    }

    @Test fun slowPrimaryAndBareEchoLeaveTimeForRealAttribution() = runTest {
        val result = lookupAddressReport("1.1.1.1", compact = true) { url, _ -> when {
            "geojs" in url -> { kotlinx.coroutines.delay(30_000); null }
            "ipx.al" in url -> """{"ip":"1.1.1.1"}"""
            else -> """{"success":true,"ip":"1.1.1.1","country_code":"AU"}"""
        } }
        assertEquals("AU", result?.country)
        assertNull(lookupAddressReport("1.1.1.1") { _, _ -> """{"ip":"1.1.1.1"}""" })
    }

    @Test fun fastestMatchingAttributedProviderWinsAndCancelsLosers() = runTest {
        val started = mutableSetOf<String>()
        var slowCancelled = false
        val result = lookupAddressReport("8.8.8.8") { url, _ ->
            started += url
            when {
                "geojs" in url -> try { kotlinx.coroutines.delay(30_000); null } finally { slowCancelled = true }
                "ipx.al" in url -> { kotlinx.coroutines.delay(10); """{"ip":"8.8.8.8","org":"winner"}""" }
                else -> { kotlinx.coroutines.delay(30_000); null }
            }
        }
        assertEquals("winner", result?.org)
        assertTrue("all sources should be launched", started.size >= 3)
        assertTrue("loser should be cancelled", slowCancelled)
    }

    @Test fun wrongEchoAndEmptyReportsCannotWinHedge() = runTest {
        val report = lookupAddressReport("8.8.8.8") { url, _ -> when {
            "geojs" in url -> """{"ip":"1.1.1.1","country_code":"US"}"""
            "ipx.al" in url -> """{"ip":"8.8.8.8"}"""
            "ipinfo.io" in url -> """{"ip":"8.8.8.8","country":"US"}"""
            else -> null
        } }
        assertEquals("US", report?.country)
        assertEquals("8.8.8.8", report?.ip)
    }

    @Test fun exitFallbackRetainsFirstPublicIpAndNeverBorrowsAnotherIpsFields() = runTest {
        suspend fun probe(info: String?, trace: String?) = lookupAddressReport(null) { url, _ -> when {
            "ipx.al" in url -> throw java.io.IOException("blocked")
            "ipinfo.io" in url -> info
            "cloudflare" in url -> trace
            else -> error("unexpected provider")
        } }
        val one = probe("""{"ip":"9.9.9.9"}""", null)!!
        assertTrue(one.basicOnly); assertEquals("9.9.9.9", one.ip)
        assertEquals("", probe("""{"ip":"9.9.9.9"}""", "ip=1.1.1.1\nloc=AU")!!.country)
        assertEquals("AU", probe(null, "ip=1.1.1.1\nloc=AU")!!.country)
        assertNull(probe("""{"ip":"10.0.0.1"}""", "ip=127.0.0.1"))
    }
    @Test fun lateTypeEnrichesOnlyTheSameExitAcrossTheServicePayload() = runTest {
        val urls = mutableListOf<String>()
        val payload = exitReportPayload { url, _, _ ->
            urls += url
            when (url) {
                "https://ipinfo.io/json" -> """{"ip":"9.9.9.9","country":"US","org":"AS42 First"}"""
                "https://ipx.al/json" -> {
                    kotlinx.coroutines.delay(150)
                    """{"ip":"9.9.9.9","org":"Other","type":{"verdict":"hosting"},"native":{"verdict":"native"}}"""
                }
                else -> null
            }
        }!!
        val r = AddressReport.parsePublic(payload, null)!!
        assertTrue(r.basicOnly); assertEquals("AS42", r.asn); assertEquals("First", r.org)
        assertEquals("hosting", r.type); assertEquals("", r.native)
        assertFalse(urls.any { "ipapi.is" in it })
    }

    @Test fun differentExitCannotDonateTypeAndFallbackRequiresMatchingPublicEcho() = runTest {
        suspend fun probe(response: String?) = lookupAddressReport(null) { url, _ -> when (url) {
            "https://ipinfo.io/json" -> """{"ip":"9.9.9.9","country":"US"}"""
            "https://ipx.al/json" -> {
                kotlinx.coroutines.delay(10)
                """{"ip":"1.1.1.1","type":{"verdict":"hosting"}}"""
            }
            "https://api.ipapi.is/?q=9.9.9.9" -> response
            else -> null
        } }!!
        assertEquals("", probe(null).type)
        assertEquals("", probe("""{"ip":"1.1.1.1","is_datacenter":true}""").type)
        assertEquals("isp", probe("""{"ip":"9.9.9.9","asn":{"type":"ISP"}}""").type)
        assertEquals("hosting", probe("""{"ip":"9.9.9.9","is_datacenter":true,"company":{"type":"isp"}}""").type)
        assertEquals("mobile", probe("""{"ip":"9.9.9.9","is_mobile":true,"asn":{"type":"isp"}}""").type)
        assertEquals("", probe("""{"ip":"9.9.9.9","is_datacenter":false,"is_mobile":false}""").type)
    }

    @Test fun onlyExplicitSelfUsesSelfPath() {
        assertEquals("https://ipx.al/json", ReportAddress.url(null))
        assertEquals("https://ipx.al/8.8.8.8/json", ReportAddress.url("8.8.8.8"))
        assertEquals("https://ipx.al/2001:4860::1/json", ReportAddress.url("[2001:4860::1]"))
        listOf("", "8.8.8.8#x", "localhost", "8.8.8.8/json").forEach { assertNull(ReportAddress.url(it)) }
    }
    @Test fun rejectsWrongEchoIncludingOldSelfResponse() {
        val json = """{"ip":"1.1.1.1"}"""
        assertNull(AddressReport.parse(json, "8.8.8.8"))
        assertNotNull(AddressReport.parse(json, null))
        assertNotNull(AddressReport.parse("""{"ip":"2001:4860:0:0:0:0:0:1"}""", "[2001:4860::1]"))
        assertNull(AddressReport.parse("""{"ip":"example.org"}""", null))
    }
    @Test fun publicParserRejectsNonPublicAndMismatchedResponses() {
        assertNull(AddressReport.parsePublic("""{"ip":"127.0.0.1"}""", null))
        assertNull(AddressReport.parsePublic("""{"ip":"1.1.1.1"}""", "8.8.8.8"))
        assertNotNull(AddressReport.parsePublic("""{"ip":"8.8.8.8"}""", "8.8.8.8"))
    }
    @Test fun responseIpMustBePublicBeforeItCanBeAttributed() {
        for (ip in listOf("127.0.0.1", "10.0.0.1", "100.64.0.1", "198.18.0.1", "192.0.2.1", "::1", "fd00::1")) {
            assertFalse("Expected non-public: $ip", IpInfoStore.isPublicRoutableIp(ip))
        }
        assertTrue(IpInfoStore.isPublicRoutableIp("8.8.8.8"))
        assertTrue(IpInfoStore.sameIp("2001:4860:0:0:0:0:0:1", "2001:4860::1"))
        assertFalse(IpInfoStore.sameIp("8.8.8.8", "1.1.1.1"))
    }
    @Test fun lookupAcceptsIdnNotUrlsOrEmptyDns() {
        assertEquals("xn--fsqu00a.example", ReportAddress.host("例子.example."))
        listOf("", "  ", "https://example.com", "1.1.1.999", "u@host", "host:443", "127.1").forEach { assertNull(it, ReportAddress.host(it)) }
    }
    @Test fun usesDnsblEvidenceNotHealthOrMissingFields() {
        fun listed(statuses: String, supported: Boolean = true): Boolean? {
            val items = statuses.split(',').filter(String::isNotEmpty).joinToString(",") { """{"status":"$it"}""" }
            return AddressReport.parse("""{"ip":"1.1.1.1","health":{"score":1},"dnsbl":{"supported":$supported,"list":[$items]}}""", null)!!.listed
        }
        assertEquals(false, listed("clean,clean")); assertEquals(true, listed("failed,listed"))
        assertNull(listed("clean,failed")); assertNull(listed("")); assertNull(listed("clean", false))
    }
    @Test fun keepsRegistrationSeparateAndParsesUnsignedAsn() {
        val r = AddressReport.parse("""{"ip":"8.8.8.8","asn":4200000000,"location":{"country":"US"},"type":{"verdict":"hosting"}}""", null)!!
        assertEquals("US", r.country); assertEquals("", r.registered); assertEquals("", r.native)
        assertEquals("AS4200000000", r.asn); assertEquals("hosting", r.type); assertNull(r.listed)
    }
}
