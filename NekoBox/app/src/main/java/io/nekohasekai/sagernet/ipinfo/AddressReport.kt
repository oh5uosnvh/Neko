package io.nekohasekai.sagernet.ipinfo

import com.google.common.net.InetAddresses
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withPermit
import java.net.IDN
import java.util.Locale

/** Null is the self route; never convert an invalid target into a self lookup. */
internal object ReportAddress {
    fun literal(raw: String): String? {
        val text = raw.trim()
        val ip = if (text.startsWith('[') && text.endsWith(']') && ':' in text) text.substring(1, text.lastIndex) else text
        if ('%' in ip || !InetAddresses.isInetAddress(ip)) return null
        return InetAddresses.toAddrString(InetAddresses.forString(ip))
    }

    fun host(raw: String): String? {
        literal(raw)?.let { return it }
        val name = runCatching { IDN.toASCII(raw.trim().removeSuffix("."), IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
        return name.lowercase(Locale.ROOT).takeIf { it.length in 1..253 && it.split('.').all { part -> part.isNotBlank() } &&
            !it.substringAfterLast('.').all(Char::isDigit) }
    }

    fun url(ip: String?): String? = if (ip == null) "https://ipx.al/json" else literal(ip)?.let { "https://ipx.al/$it/json" }
}

internal data class AddressReport(
    val ip: String, val country: String, val city: String, val asn: String, val org: String,
    val registered: String, val native: String, val type: String, val listed: Boolean?, val localLabel: String,
    val basicOnly: Boolean = false,
) {
    val hasAttribution get() = country.isNotBlank() || city.isNotBlank() || asn.isNotBlank() || org.isNotBlank() || localLabel.isNotBlank()

    companion object {
        private fun JsonObject.text(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        private fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        private fun JsonObject.array(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
        private fun country(code: String) = code.uppercase(Locale.ROOT).takeIf { it in Locale.getISOCountries() }.orEmpty()
        fun parseIpInfo(json: String, expected: String?): AddressReport? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            val ip = ReportAddress.literal(obj.text("ip")) ?: return null
            if (!IpInfoStore.isPublicRoutableIp(ip) || (expected != null && !IpInfoStore.sameIp(ip, expected))) return null
            val code = country(obj.text("country"))
            val rawOrg = obj.text("org").trim()
            val first = rawOrg.substringBefore(' ')
            val asn = first.takeIf { it.startsWith("AS", true) }?.drop(2)?.toLongOrNull()
                ?.takeIf { it in 1..4294967295L }?.let { "AS$it" }.orEmpty()
            val org = if (asn.isBlank()) rawOrg else rawOrg.substringAfter(' ', "")
            AddressReport(ip, code, obj.text("city"), asn, org, "", "", "", null, "", basicOnly = true)
                .takeIf { expected == null || it.hasAttribution }
        }.getOrNull()

        fun parseGeoJs(json: String, expected: String?): AddressReport? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            val ip = ReportAddress.literal(obj.text("ip")) ?: return null
            if ((expected != null && !IpInfoStore.sameIp(ip, expected)) || !IpInfoStore.isPublicRoutableIp(ip)) return null
            val asn = obj.text("asn").toLongOrNull()?.takeIf { it in 1..4294967295L }?.let { "AS$it" }.orEmpty()
            AddressReport(ip, country(obj.text("country_code")), obj.text("city"), asn, obj.text("organization_name"),
                "", "", "", null, "").takeIf { it.hasAttribution }
        }.getOrNull()

        fun parsePublic(json: String, expectedIp: String?): AddressReport? = parse(json, expectedIp)
            ?.takeIf { IpInfoStore.isPublicRoutableIp(it.ip) && (expectedIp == null || IpInfoStore.sameIp(it.ip, expectedIp)) }
        fun parse(json: String, expectedIp: String?): AddressReport? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            val ip = ReportAddress.literal(obj.text("ip")) ?: return null
            if (expectedIp != null && ip != ReportAddress.literal(expectedIp)) return null
            val loc = obj.obj("location")
            val nat = obj.obj("native")
            val dnsbl = obj.obj("dnsbl")
            val checks = dnsbl?.array("list")?.map { if (it.isJsonObject) it.asJsonObject.text("status") else "" }.orEmpty()
            val listed = when {
                dnsbl?.text("supported") != "true" -> null
                "listed" in checks -> true
                checks.isNotEmpty() && checks.all { it == "clean" } -> false
                else -> null
            }
            AddressReport(ip, country(loc?.text("country").orEmpty()), loc?.text("city").orEmpty(),
                obj.text("asn").removePrefix("AS").toLongOrNull()?.takeIf { it in 1..4294967295L }?.let { "AS$it" }.orEmpty(),
                obj.text("org"), country(nat?.text("regCountry").orEmpty()), nat?.text("verdict").orEmpty(),
                obj.obj("type")?.text("verdict").orEmpty(), listed,
                obj.array("cn")?.firstOrNull { it.isJsonObject && it.asJsonObject.text("name") == "纯真 (zxinc)" }?.asJsonObject?.text("text").orEmpty(),
                obj.get("basic_only")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false)
        }.getOrNull()
    }
}

/** All three calls use the same captured route. A failed confirmation cannot veto an observation. */
internal suspend fun exitReportPayload(fetch: suspend (String, Long, Int) -> String?): String? {
    suspend fun read(url: String, limit: Long, ms: Int): String? = try {
        withTimeoutOrNull(ms.toLong()) { fetch(url, limit, ms) }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    fun basic(ip: String, country: String, city: String = "", asn: String = "", org: String = "") = JsonObject().apply {
        addProperty("ip", ip); addProperty("basic_only", true); addProperty("asn", asn); addProperty("org", org)
        add("location", JsonObject().apply { addProperty("country", country); addProperty("city", city) })
    }
    val attempts: List<suspend () -> AddressReport?> = listOf(
        { read("https://ipx.al/json", 256 * 1024L, 8000)?.let { AddressReport.parsePublic(it, null) } },
        { read("https://ipinfo.io/json", 16 * 1024L, 5000)?.let { AddressReport.parseIpInfo(it, null) } },
        { read("https://www.cloudflare.com/cdn-cgi/trace", 16 * 1024L, 4000)?.let {
            IpInfoStore.parseCloudflareTrace(it.encodeToByteArray())?.takeIf { parsed -> IpInfoStore.isPublicRoutableIp(parsed.ip) }
                ?.let { parsed -> AddressReport(parsed.ip, parsed.countryCode, "", "", "", "", "", "", null, "", basicOnly = true) }
        } },
        { read("https://get.geojs.io/v1/ip/geo.json", 16 * 1024L, 6000)?.let { AddressReport.parseGeoJs(it, null) } },
        { read("https://api.ip.sb/geoip", 16 * 1024L, 6000)?.let { AddressReport.parsePublic(it, null) } },
    )
    val payload: String? = kotlinx.coroutines.coroutineScope {
        val channel = kotlinx.coroutines.channels.Channel<AddressReport?>(attempts.size)
        val permits = kotlinx.coroutines.sync.Semaphore(4)
        attempts.forEach { attempt -> launch {
            val result = try { permits.withPermit { attempt()?.takeIf { IpInfoStore.isPublicRoutableIp(it.ip) } } }
                catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
            channel.send(result)
        } }
        var selected: String? = null
        repeat(attempts.size) {
            val report = channel.receive()
            if (selected == null && report != null) selected = basic(report.ip, report.country, report.city, report.asn, report.org).toString()
        }
        selected
    }
    return payload
}

/** Only a verified exit observation can supply a self IP. Entry lookups use target-specific APIs. */
internal suspend fun lookupAddressReport(ip: String?, compact: Boolean = false,
    get: suspend (String, Long) -> String?): AddressReport? {
    val expected = ip?.let(ReportAddress::literal)
    if (ip != null && (expected == null || !IpInfoStore.isPublicRoutableIp(expected))) return null
    val ipxUrl = ReportAddress.url(expected) ?: return null
    if (expected == null) return exitReportPayload { url, limit, _ -> get(url, limit) }?.let { AddressReport.parsePublic(it, null) }

    suspend fun read(url: String, limit: Long, timeout: Long): String? = try {
        withTimeoutOrNull(timeout) { get(url, limit) }
    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }

    // Fan out across the existing target-specific providers. A bounded worker pool
    // keeps this lookup from multiplying sockets, while each provider is isolated
    // so malformed responses and transient failures cannot veto another source.
    val providers: List<suspend () -> AddressReport?> = listOf(
        { read("https://get.geojs.io/v1/ip/geo/$expected.json", 16 * 1024L, 6_000L)
            ?.let { AddressReport.parseGeoJs(it, expected) } },
        { read(ipxUrl, 256 * 1024L, 9_000L)?.let { AddressReport.parsePublic(it, expected) } },
        { read("https://ipinfo.io/$expected/json", 32 * 1024L, 6_000L)
            ?.let { AddressReport.parseIpInfo(it, expected) } },
        { read("https://ipwho.is/$expected", 64 * 1024L, 6_000L)?.let { body ->
            val owner = IpInfoStore.parseIpWhoisOwner(body.encodeToByteArray(), expected) ?: return@let null
            AddressReport(expected, owner.countryCode.uppercase(Locale.ROOT), "", owner.asn, owner.organization,
                "", "", "", null, "", basicOnly = true).takeIf { it.hasAttribution }
        } },
    )
    return kotlinx.coroutines.coroutineScope {
        val results = kotlinx.coroutines.channels.Channel<AddressReport?>(providers.size)
        val permits = kotlinx.coroutines.sync.Semaphore(3)
        providers.forEach { provider ->
            launch {
                val result = try {
                    permits.withPermit { provider()?.takeIf { IpInfoStore.sameIp(it.ip, expected) && it.hasAttribution } }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { null }
                results.send(result)
            }
        }
        var winner: AddressReport? = null
        repeat(providers.size) {
            val result = results.receive()
            if (winner == null && result != null) winner = result
        }
        winner
    }
}
