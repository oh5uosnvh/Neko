package io.nekohasekai.sagernet.fmt.openvpn

import com.google.common.net.InetAddresses
import moe.matsuri.nb4a.SingBoxOptions
import java.util.Locale

internal val openVpnModes = listOf("tls", "static_key")
internal val openVpnNetworks = listOf("udp", "udp4", "udp6", "tcp", "tcp4", "tcp6")
internal val openVpnNameTypes = listOf("", "subject", "name", "name-prefix")
internal val openVpnTlsVersions = listOf("", "1.2", "1.3")
internal val openVpnControlWraps = listOf("", "tls_auth", "tls_crypt", "tls_crypt_v2")
internal val openVpnKeyDirections = listOf("", "server", "client")

private val staticCiphers = setOf(
    "BF-CBC", "DES-CBC", "DES-EDE-CBC", "DES-EDE3-CBC", "CAST5-CBC",
    "AES-128-CBC", "AES-192-CBC", "AES-256-CBC", "ARIA-128-CBC", "ARIA-192-CBC", "ARIA-256-CBC",
    "CAMELLIA-128-CBC", "CAMELLIA-192-CBC", "CAMELLIA-256-CBC", "SEED-CBC", "SM4-CBC",
)
private val digests = setOf("SHA1", "SHA224", "SHA256", "SHA384", "SHA512", "RIPEMD160", "MD5")
private val hexFingerprint = Regex("[0-9a-f]{64}")

private val openVpnAdvancedOptions = mapOf(
    "topology" to vpnEnum("net30", "p2p", "subnet"),
    "route_no_pull" to vpnBoolean,
    "pull_filters" to vpnArray(vpnObject(mapOf("action" to vpnEnum("accept", "ignore", "reject"), "text" to vpnString()))),
    "routes" to vpnArray(vpnString { isVpnPrefix(it) }),
    "redirect_gateway" to vpnBoolean,
    "ping_interval" to vpnDuration,
    "ping_restart" to vpnDuration,
    "handshake_window" to vpnDuration,
    "mss_fix" to vpnUInt(),
    "fragment" to vpnUInt(),
    "explicit_exit_notify" to vpnUInt(),
    "static_key_path" to vpnPath(),
    "tls" to vpnObject(mapOf(
        "certificate_path" to vpnPath(),
        "client_certificate_path" to vpnPath(),
        "client_key_path" to vpnPath(),
        "crl_path" to vpnPath(),
        "control_wrap" to vpnObject(mapOf("key_path" to vpnPath())),
    )),
)

private fun isVpnPrefix(value: String): Boolean {
    val ip = value.substringBefore('/')
    val length = value.substringAfter('/', "")
    return InetAddresses.isInetAddress(ip) && length.isNotEmpty() && length.all { it in '0'..'9' } &&
        (length.toIntOrNull() ?: -1) in 0..(if (':' in ip) 128 else 32)
}

fun buildSingBoxEndpointOpenVPNBean(bean: OpenVPNBean): SingBoxOptions.Endpoint {
    require(bean.tlsInsecure != true) { "This legacy profile requested insecure TLS. Re-save it with a trusted CA or server fingerprint." }
    val host = vpnHost(bean.serverAddress)
    val port = vpnPort(bean.serverPort)
    val mode = bean.mode.orEmpty().ifEmpty { "tls" }
    val network = bean.network.orEmpty().ifEmpty { "udp" }
    require(mode in openVpnModes) { "Select a supported OpenVPN mode." }
    require(network in openVpnNetworks) { "Select a supported OpenVPN transport." }
    val options = vpnAdvanced(bean.advancedJson, openVpnAdvancedOptions)
    val tls = options.vpnSubOptions("tls")
    val wrap = tls.vpnSubOptions("control_wrap")
    val addresses = vpnList(bean.address)
    require(addresses.all(::isVpnPrefix)) { "Tunnel addresses must be IPv4 or IPv6 CIDR prefixes." }
    val peer4 = bean.peerAddress.orEmpty().trim()
    val peer6 = bean.peerAddressIPv6.orEmpty().trim()
    require(peer4.isEmpty() || (':' !in peer4 && InetAddresses.isInetAddress(peer4))) { "Invalid IPv4 tunnel peer address." }
    require(peer6.isEmpty() || (':' in peer6 && InetAddresses.isInetAddress(peer6))) { "Invalid IPv6 tunnel peer address." }
    val cipher = bean.cipher.orEmpty().trim().uppercase(Locale.ROOT)
    val auth = bean.auth.orEmpty().trim().uppercase(Locale.ROOT)
    require(auth.isEmpty() || auth in digests) { "Use a supported OpenVPN authentication digest (for example, SHA256)." }
    options.vpnText("auth", auth)
    if (addresses.isNotEmpty()) options["address"] = addresses
    options.vpnText("peer_address", peer4)
    options.vpnText("peer_address_ipv6", peer6)

    val fragment = options["fragment"] as? Long ?: 0L
    require(fragment == 0L || (fragment >= 68 && network.startsWith("udp"))) { "Fragment must be zero or at least 68 and use UDP." }
    require(options["explicit_exit_notify"] in listOf(null, 0L) || network.startsWith("udp")) { "Explicit exit notification requires UDP." }
    @Suppress("UNCHECKED_CAST") // vpnObject produces a map for every pull filter.
    (options["pull_filters"] as? List<Map<String, Any>>)?.forEach {
        require("action" in it && "text" in it) { "Each pull filter needs action and text." }
    }

    if (mode == "static_key") {
        require(tls.isEmpty() && wrap.isEmpty() && listOf(bean.certificate, bean.clientCertificate, bean.clientKey,
            bean.peerFingerprint, bean.tlsServerName, bean.tlsServerNameType, bean.tlsVersionMin, bean.tlsVersionMax,
            bean.controlWrapType, bean.controlWrapKey, bean.controlWrapDirection, bean.dataCiphers, bean.dataCiphersFallback)
            .all { it.isNullOrBlank() }) { "Clear TLS and data-cipher negotiation settings before using static-key mode." }
        require(bean.username.isNullOrEmpty() && bean.password.isNullOrEmpty()) { "Username and password require TLS mode." }
        require(options["route_no_pull"] != true && "pull_filters" !in options && "handshake_window" !in options) {
            "Pull filters, route_no_pull, and handshake_window require TLS mode."
        }
        require(vpnExclusive(bean.staticKey, options, "static_key_path", "static key")) { "Static-key mode requires a shared key." }
        require(cipher in staticCiphers) { "Static-key mode requires a supported CBC cipher (for example, AES-256-CBC)." }
        require(addresses.isNotEmpty()) { "Static-key mode requires a local tunnel CIDR address." }
        require(addresses.any { ':' !in it } == peer4.isNotEmpty() && addresses.any { ':' in it } == peer6.isNotEmpty()) {
            "Static-key mode requires a peer address for each configured tunnel address family."
        }
        val direction = bean.keyDirection.orEmpty()
        require(direction in openVpnKeyDirections) { "Select a supported static-key direction." }
        options.vpnText("key_direction", direction)
        options.vpnText("static_key", bean.staticKey)
        options["cipher"] = cipher
    } else {
        require(listOf(bean.staticKey, bean.keyDirection, bean.cipher).all { it.isNullOrBlank() } && "static_key_path" !in options) {
            "Clear the static-key settings before using TLS mode."
        }
        options.vpnText("username", bean.username, trim = false)
        options.vpnText("password", bean.password, trim = false)
        val ciphers = bean.dataCiphers.orEmpty().replace(':', ',').let(::vpnList).map { it.uppercase(Locale.ROOT) }
        if (ciphers.isNotEmpty()) options["data_ciphers"] = ciphers
        options.vpnText("data_ciphers_fallback", bean.dataCiphersFallback?.uppercase(Locale.ROOT))

        val fingerprints = vpnList(bean.peerFingerprint).map { it.replace(":", "").lowercase(Locale.ROOT) }
        require(fingerprints.all(hexFingerprint::matches)) { "OpenVPN fingerprints must be full SHA-256 certificate fingerprints." }
        val hasCa = vpnExclusive(bean.certificate, tls, "certificate_path", "CA certificate")
        require(hasCa || fingerprints.isNotEmpty()) { "OpenVPN TLS needs a CA certificate or a full server fingerprint." }
        val cert = vpnExclusive(bean.clientCertificate, tls, "client_certificate_path", "client certificate")
        val key = vpnExclusive(bean.clientKey, tls, "client_key_path", "client key")
        require(cert == key) { "Client certificate and client private key must be supplied together." }
        tls.vpnText("certificate", bean.certificate)
        tls.vpnText("client_certificate", bean.clientCertificate)
        tls.vpnText("client_key", bean.clientKey)
        if (fingerprints.isNotEmpty()) tls["peer_fingerprint"] = fingerprints
        val nameType = bean.tlsServerNameType.orEmpty()
        require(nameType in openVpnNameTypes && (nameType.isEmpty() || !bean.tlsServerName.isNullOrBlank())) {
            "Server certificate name matching requires a name and a valid match type."
        }
        tls.vpnText("server_name", bean.tlsServerName)
        tls.vpnText("server_name_type", nameType)
        val min = bean.tlsVersionMin.orEmpty()
        val max = bean.tlsVersionMax.orEmpty()
        require(min in openVpnTlsVersions && max in openVpnTlsVersions && (max.isEmpty() || min <= max)) {
            "Select a valid TLS version range (TLS 1.2 or newer)."
        }
        tls.vpnText("version_min", min)
        tls.vpnText("version_max", max)
        val wrapType = bean.controlWrapType.orEmpty()
        val wrapDirection = bean.controlWrapDirection.orEmpty()
        require(wrapType in openVpnControlWraps) { "Select a supported OpenVPN control-channel protection type." }
        val hasWrapKey = vpnExclusive(bean.controlWrapKey, wrap, "key_path", "control-channel key")
        require(hasWrapKey == wrapType.isNotEmpty()) { "Control-channel protection needs both a type and a key." }
        require(wrapDirection in openVpnKeyDirections && (wrapDirection.isEmpty() || wrapType == "tls_auth")) {
            "Control-channel key direction applies only to tls-auth."
        }
        if (wrapType.isNotEmpty()) {
            wrap["type"] = wrapType
            wrap.vpnText("key", bean.controlWrapKey)
            wrap.vpnText("direction", wrapDirection)
            tls["control_wrap"] = wrap
        }
        options["tls"] = tls
    }
    return SingBoxOptions.Endpoint().apply {
        type = "openvpn-client"
        _hack_config_map["server"] = host
        _hack_config_map["server_port"] = port
        _hack_config_map["address"] = addresses
        if (peer4.isNotEmpty()) _hack_config_map["peer_address"] = peer4
        if (peer6.isNotEmpty()) _hack_config_map["peer_address_ipv6"] = peer6
        _hack_config_map["mode"] = mode
        _hack_config_map["network"] = network
        _hack_config_map["mtu"] = vpnMtu(bean.mtu, 1500)
        _hack_config_map.putAll(options)
        if (mode == "tls") {
            val tls = options.getOrPut("tls") { mutableMapOf<String, Any>() } as MutableMap<String, Any>
            tls.vpnText("certificate", bean.certificate)
            tls.vpnText("client_certificate", bean.clientCertificate)
            tls.vpnText("client_key", bean.clientKey)
            tls.vpnText("server_name", bean.tlsServerName)
            val nameType = bean.tlsServerNameType.orEmpty()
            if (nameType.isNotEmpty()) tls["server_name_type"] = nameType
            bean.tlsVersionMin.orEmpty().takeIf(String::isNotBlank)?.let { tls["version_min"] = it }
            bean.tlsVersionMax.orEmpty().takeIf(String::isNotBlank)?.let { tls["version_max"] = it }
            val fingerprints = vpnList(bean.peerFingerprint)
            if (fingerprints.isNotEmpty()) tls["peer_fingerprint"] = fingerprints
            val wrapType = bean.controlWrapType.orEmpty()
            if (wrapType.isNotEmpty()) {
                val wrapKey = bean.controlWrapKey.orEmpty().trim()
                val wrap = mutableMapOf<String, Any>("type" to wrapType)
                if (wrapKey.isNotEmpty()) wrap["key"] = listOf(wrapKey)
                bean.controlWrapDirection.orEmpty().takeIf(String::isNotBlank)?.let { wrap["direction"] = it }
                tls["control_wrap"] = wrap
            }
            _hack_config_map["tls"] = tls
        }
        val ciphers = bean.dataCiphers.orEmpty().replace(':', ',').let(::vpnList)
        if (ciphers.isNotEmpty()) _hack_config_map["data_ciphers"] = ciphers
        bean.dataCiphersFallback.orEmpty().takeIf(String::isNotBlank)?.let { _hack_config_map["data_ciphers_fallback"] = it }
        bean.auth.orEmpty().takeIf(String::isNotBlank)?.let { _hack_config_map["auth"] = it }
        val staticKey = bean.staticKey.orEmpty().trim()
        if (staticKey.isNotEmpty()) _hack_config_map["static_key"] = listOf(staticKey)
        bean.keyDirection.orEmpty().takeIf(String::isNotBlank)?.let { _hack_config_map["key_direction"] = it }
        bean.cipher.orEmpty().takeIf(String::isNotBlank)?.let { _hack_config_map["cipher"] = it }
    }
}
