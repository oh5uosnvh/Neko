package io.nekohasekai.sagernet.bg

import com.google.common.net.InetAddresses
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.Strictness
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.fmt.FakeDnsRanges
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetAddress

/** The subset of sing-tun v0.7.10's native Options that Android's VPN Builder applies. */
internal class AndroidTunOptions private constructor(
    val mtu: Int,
    val addresses: List<Prefix>,
    val dnsServers: List<InetAddress>,
    private val familyMode: Int,
) {
    data class Prefix(val address: InetAddress, val length: Int) {
        // The app advertises the first TUN address's next neighbour as its virtual DNS peer.
        fun dnsPeer(): InetAddress {
            val next = InetAddresses.increment(address)
            val hostBits = address.address.size * 8 - length
            val peer = BigInteger(1, next.address)
            val hostMask = BigInteger.ONE.shiftLeft(hostBits) - BigInteger.ONE
            val last = BigInteger(1, address.address).or(hostMask)
            // IPv4's broadcast address is unusable except on point-to-point (/31) links.
            val lastUsable = if (address is Inet4Address && hostBits > 1) last - BigInteger.ONE else last
            require(peer <= lastUsable && !next.isLoopbackAddress && !next.isMulticastAddress) {
                "No usable DNS peer in TUN prefix $this"
            }
            return next
        }
    }

    fun routes(bypassLan: Boolean, fakeDns: Boolean, publicIPv4Routes: () -> List<String>): List<String> = buildList {
        if (!bypassLan) {
            if (familyMode != IPv6Mode.ONLY) add("0.0.0.0/0")
            if (familyMode != IPv6Mode.DISABLE) add("::/0")
        } else {
            if (familyMode != IPv6Mode.ONLY) addAll(publicIPv4Routes())
            if (familyMode != IPv6Mode.DISABLE) add("2000::/3") // Android issue 149636790
            // Private VPN DNS must still enter the tunnel when LAN traffic bypasses it.
            dnsServers.forEach { add("${InetAddresses.toAddrString(it)}/${it.address.size * 8}") }
            addAll(FakeDnsRanges.lanBypassRoutes(familyMode, fakeDns))
        }
    }

    companion object {
        private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

        fun parse(options: String, platform: String, ipv6Mode: Int): AndroidTunOptions {
            val wire = requireNotNull(gson.fromJson(options, JsonObject::class.java)) { "Missing TUN options" }
            val platformOptions = requireNotNull(gson.fromJson(platform, JsonObject::class.java)) { "Missing platform options" }
            require(platformOptions.size() == 0) { "Unsupported TUN platform options: ${platformOptions.keySet()}" }
            validateNativeOptions(wire)
            val mtu = wire["MTU"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()
            require(mtu != null && mtu in 1..65535) { "Invalid TUN MTU" }
            val v4 = wire.strings("Inet4Address").map { prefix(it, 32) }
            val v6 = wire.strings("Inet6Address").map { prefix(it, 128) }
            require(v4.isNotEmpty() || v6.isNotEmpty()) { "TUN requires an address" }
            require((ipv6Mode != IPv6Mode.ONLY || v4.isEmpty()) && (ipv6Mode != IPv6Mode.DISABLE || v6.isEmpty())) {
                "TUN addresses conflict with app IPv6 mode"
            }
            val addresses = v4 + v6
            require(!wire.has("DNSServers") || !wire.has("DNSAddress")) { "Conflicting TUN DNS fields" }
            val dnsMode = wire["DNSMode"]?.asString.orEmpty()
            val explicitDns = wire.strings(if (wire.has("DNSAddress")) "DNSAddress" else "DNSServers")
            require(dnsMode != "disabled" || explicitDns.isEmpty()) { "TUN DNS addresses set while DNS is disabled" }
            val dns = if (dnsMode == "disabled") emptyList() else explicitDns.map { text ->
                numericAddress(text).also {
                    require(if (it is Inet4Address) v4.isNotEmpty() else v6.isNotEmpty()) { "TUN DNS family has no address" }
                }
            }.ifEmpty { listOfNotNull(v4.firstOrNull()?.dnsPeer(), v6.firstOrNull()?.dnsPeer()) }
            require(dns.none { server -> addresses.any { it.address == server } }) { "DNS collides with a TUN address" }
            val mode = when {
                v4.isEmpty() -> IPv6Mode.ONLY
                v6.isEmpty() -> IPv6Mode.DISABLE
                else -> IPv6Mode.ENABLE
            }
            return AndroidTunOptions(mtu, addresses, dns.distinct(), mode)
        }

        private fun numericAddress(text: String): InetAddress {
            require('%' !in text) { "Scoped TUN address is unsupported" }
            val ip = InetAddresses.forString(text) // Numeric literals only; never consult the system resolver.
            require((ip !is Inet4Address || ':' !in text) && !ip.isAnyLocalAddress && !ip.isLoopbackAddress &&
                !ip.isMulticastAddress && text != "255.255.255.255") { "Invalid TUN address: $text" }
            return ip
        }

        private fun prefix(text: String, bits: Int): Prefix {
            val ip = numericAddress(text.substringBefore('/'))
            val length = text.substringAfter('/', "").toIntOrNull()
            require(ip.address.size * 8 == bits && length != null && length in 0..bits) { "Invalid TUN prefix: $text" }
            return Prefix(ip, length)
        }

        private fun JsonObject.strings(key: String): List<String> {
            val value = this[key] ?: return emptyList()
            if (value.isJsonNull) return emptyList() // nil Go slice
            require(value.isJsonArray) { "Expected TUN $key array" }
            return value.asJsonArray.map {
                require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "Expected string in TUN $key" }
                it.asString
            }
        }

        // Go marshals the whole struct, including zero values and sing-box's Linux defaults.
        // A custom route or package policy cannot silently supersede the app's Builder policy.
        private fun validateNativeOptions(wire: JsonObject) {
            for ((key, value) in wire.entrySet()) {
                val supported = when (key) {
                    "MTU", "Inet4Address", "Inet6Address", "DNSServers", "DNSAddress" -> true
                    "NetNs" -> value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.isEmpty()
                    "DNSMode" -> value.isJsonPrimitive && value.asJsonPrimitive.isString &&
                        value.asString in listOf("", "disabled", "native", "hijack")
                    "AutoRedirectResetMark" -> value.toString() in listOf("0", "8229")
                    "AutoRedirectNFQueue" -> value.toString() in listOf("0", "100")
                    // sing-box supplies this hint even when interface_name is unset. Android assigns the actual name.
                    "Name" -> value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.matches(Regex("(?:tun[0-9]*)?"))
                    "IPRoute2TableIndex" -> value.toString() in listOf("0", "2022")
                    "IPRoute2RuleIndex" -> value.toString() in listOf("0", "9000")
                    "IPRoute2AutoRedirectFallbackRuleIndex" -> value.toString() in listOf("0", "32768")
                    "AutoRedirectInputMark" -> value.toString() in listOf("0", "8227")
                    "AutoRedirectOutputMark" -> value.toString() in listOf("0", "8228")
                    "InterfaceFinder", "InterfaceMonitor", "Logger" -> value.isJsonNull
                    "FileDescriptor" -> value.toString() == "0"
                    "Inet4Gateway", "Inet6Gateway" -> value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.isEmpty()
                    "GSO", "AutoRoute", "InterfaceScope", "AutoRedirectMarkMode", "StrictRoute",
                    "ExcludeMPTCP", "EXP_ExternalConfiguration", "EXP_DisableDNSHijack",
                    "EXP_MultiPendingPackets", "EXP_SendMsgX" -> value.toString() == "false"
                    "Inet4LoopbackAddress", "Inet6LoopbackAddress", "Inet4RouteAddress", "Inet6RouteAddress",
                    "Inet4RouteExcludeAddress", "Inet6RouteExcludeAddress", "IncludeInterface", "ExcludeInterface",
                    "IncludeUID", "ExcludeUID", "IncludeAndroidUser", "IncludePackage", "ExcludePackage",
                    "IncludeMACAddress", "ExcludeMACAddress" ->
                        value.isJsonNull || value.isJsonArray && value.asJsonArray.size() == 0
                    else -> false
                }
                require(supported) { "Unsupported Android TUN option: $key" }
            }
        }
    }
}
