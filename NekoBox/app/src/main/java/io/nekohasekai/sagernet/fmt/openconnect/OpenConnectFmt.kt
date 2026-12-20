package io.nekohasekai.sagernet.fmt.openconnect

import io.nekohasekai.sagernet.fmt.openvpn.vpnAdvanced
import io.nekohasekai.sagernet.fmt.openvpn.vpnArray
import io.nekohasekai.sagernet.fmt.openvpn.vpnBoolean
import io.nekohasekai.sagernet.fmt.openvpn.vpnDuration
import io.nekohasekai.sagernet.fmt.openvpn.vpnExclusive
import io.nekohasekai.sagernet.fmt.openvpn.vpnHost
import io.nekohasekai.sagernet.fmt.openvpn.vpnList
import io.nekohasekai.sagernet.fmt.openvpn.vpnMtu
import io.nekohasekai.sagernet.fmt.openvpn.vpnObject
import io.nekohasekai.sagernet.fmt.openvpn.vpnPath
import io.nekohasekai.sagernet.fmt.openvpn.vpnPort
import io.nekohasekai.sagernet.fmt.openvpn.vpnString
import io.nekohasekai.sagernet.fmt.openvpn.vpnSubOptions
import io.nekohasekai.sagernet.fmt.openvpn.vpnText
import io.nekohasekai.sagernet.fmt.openvpn.vpnUInt
import moe.matsuri.nb4a.SingBoxOptions
import java.net.URI

internal val openConnectFlavors = listOf("anyconnect", "gp", "fortinet", "f5", "pulse", "nc")
internal val openConnectTokenModes = listOf("", "totp", "hotp", "stoken", "oidc")
private val sha256HexPin = Regex("sha256:[0-9A-Fa-f]{64}")
private val sha256Base64Pin = Regex("pin-sha256:[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=?")

private val openConnectAdvancedOptions = mapOf(
    "reported_os" to vpnString { it.none(Char::isISOControl) },
    "user_agent" to vpnString { it.none(Char::isISOControl) },
    "version" to vpnString { it.none(Char::isISOControl) },
    "local_hostname" to vpnString { it.none(Char::isISOControl) },
    "udp_timeout" to vpnDuration,
    "dtls_local_port" to vpnUInt(65535),
    "compression_disabled" to vpnBoolean,
    "ipv6_disabled" to vpnBoolean,
    "http_keepalive_disabled" to vpnBoolean,
    "tcp_keep_alive_enabled" to vpnBoolean,
    "dpd_interval" to vpnDuration,
    "reconnect_timeout" to vpnDuration,
    "token" to vpnObject(mapOf(
        "secret_path" to vpnPath(),
        "pin" to vpnString(),
        "password" to vpnString(),
        "device_id" to vpnString(),
        "counter" to vpnUInt(Long.MAX_VALUE),
    )),
    "tls" to vpnObject(mapOf(
        "certificate_authority_path" to vpnPath(),
        "client_certificate_path" to vpnPath(),
        "client_key_path" to vpnPath(),
        "mca_certificate" to vpnString(),
        "mca_certificate_path" to vpnPath(),
        "mca_key" to vpnString(),
        "mca_key_path" to vpnPath(),
        "mca_key_password" to vpnString(),
    )),
    "form_entries" to vpnArray(vpnObject(mapOf(
        "form_id" to vpnString(),
        "submission_key" to vpnString(),
        "name" to vpnString(),
        "value" to vpnString(allowEmpty = true),
    ))),
)

fun buildSingBoxEndpointOpenConnectBean(bean: OpenConnectBean): SingBoxOptions.Endpoint {
    require(bean.tlsInsecure != true) { "This legacy profile requested insecure TLS. Re-save it with trusted server credentials." }
    val host = vpnHost(bean.serverAddress)
    val authority = if (':' in host) "[$host]" else host
    val path = bean.serverPath.orEmpty().trim()
    val server = "https://$authority:${vpnPort(bean.serverPort)}$path"
    require(path.isEmpty() || (path.startsWith('/') && path.all { it.code in 33..126 } &&
        runCatching { URI(server) }.getOrNull()?.rawPath == path)) {
        "The optional server path must start with / and contain no query or fragment. Percent-encode spaces and non-ASCII characters."
    }
    val flavor = bean.flavor.orEmpty().ifEmpty { "anyconnect" }
    require(flavor in openConnectFlavors) { "Select a supported OpenConnect protocol." }
    val options = vpnAdvanced(bean.advancedJson, openConnectAdvancedOptions)
    val tls = options.vpnSubOptions("tls")
    val token = options.vpnSubOptions("token")

    vpnExclusive(bean.certificateAuthority, tls, "certificate_authority_path", "CA certificate")
    val cert = vpnExclusive(bean.clientCertificate, tls, "client_certificate_path", "client certificate")
    val key = vpnExclusive(bean.clientKey, tls, "client_key_path", "client key")
    require(cert == key && (key || bean.clientKeyPassword.isNullOrEmpty())) {
        "Supply both a client certificate and private key before setting its password."
    }
    val mcaCert = vpnExclusive(tls["mca_certificate"] as? String, tls, "mca_certificate_path", "MCA certificate")
    val mcaKey = vpnExclusive(tls["mca_key"] as? String, tls, "mca_key_path", "MCA key")
    require(mcaCert == mcaKey && (mcaKey || "mca_key_password" !in tls)) { "Supply both the MCA certificate and private key." }
    require(!mcaCert || flavor == "anyconnect") { "MCA credentials require the AnyConnect protocol." }
    tls.vpnText("certificate_authority", bean.certificateAuthority)
    tls.vpnText("client_certificate", bean.clientCertificate)
    tls.vpnText("client_key", bean.clientKey)
    tls.vpnText("client_key_password", bean.clientKeyPassword, trim = false)
    tls.vpnText("server_name", bean.tlsServerName?.takeUnless(String::isBlank)?.let(::vpnHost))
    val fingerprints = vpnList(bean.peerFingerprint)
    require(fingerprints.all { sha256HexPin.matches(it) || sha256Base64Pin.matches(it) }) {
        "Use complete SHA-256 public-key pins (sha256:hex or pin-sha256:base64)."
    }
    if (fingerprints.isNotEmpty()) tls["peer_fingerprint"] = fingerprints
    if (tls.isNotEmpty()) options["tls"] = tls

    val tokenMode = bean.tokenMode.orEmpty()
    require(tokenMode in openConnectTokenModes && (tokenMode.isEmpty() ||
        (!bean.tokenSecret.isNullOrBlank() xor ("secret_path" in token)))) {
        "Choose a supported software-token mode and provide exactly one token secret source."
    }
    if (tokenMode.isNotEmpty()) {
        token["mode"] = tokenMode
        if (!bean.tokenSecret.isNullOrBlank()) token["secret"] = bean.tokenSecret.orEmpty()
    } else {
        require(bean.tokenSecret.isNullOrBlank() && token.isEmpty()) { "Set a software-token mode before configuring a token secret." }
    }
    if (token.isNotEmpty()) options["token"] = token

    options.vpnText("auth_group", bean.authGroup)
    options.vpnText("username", bean.username, trim = false)
    options.vpnText("password", bean.password, trim = false)
    val mtu = vpnMtu(bean.mtu, 1400)
    val udpDisabled = bean.noUdp == true
    options["no_udp"] = udpDisabled
    options["mtu"] = mtu
    if (udpDisabled) {
        require("dtls_local_port" !in options) { "DTLS local port requires UDP." }
    }
    return SingBoxOptions.Endpoint().apply {
        type = "openconnect"
        _hack_config_map["server"] = server
        _hack_config_map["flavor"] = flavor
        _hack_config_map["no_udp"] = udpDisabled
        _hack_config_map["mtu"] = mtu
        _hack_config_map.putAll(options)
        _hack_config_map["username"] = bean.username.orEmpty()
        _hack_config_map["password"] = bean.password.orEmpty()
        _hack_config_map["auth_group"] = bean.authGroup.orEmpty()
    }
}
