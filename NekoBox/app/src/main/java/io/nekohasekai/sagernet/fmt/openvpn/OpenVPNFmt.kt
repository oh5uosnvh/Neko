package io.nekohasekai.sagernet.fmt.openvpn

import com.google.gson.JsonParser
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.JavaUtil

fun buildSingBoxEndpointOpenVPNBean(bean: OpenVPNBean): SingBoxOptions.Endpoint_OpenVPNOptions {
    require(!bean.serverAddress.isNullOrBlank()) { "OpenVPN server is required" }
    val port = bean.serverPort ?: error("OpenVPN port is required")
    require(port in 1..65535) { "OpenVPN port is invalid" }
    return SingBoxOptions.Endpoint_OpenVPNOptions().apply {
        type = "openvpn-client"
        server = bean.serverAddress
        server_port = bean.serverPort
        mode = bean.mode
        network = bean.network
        username = bean.username
        password = bean.password
        address = bean.address
        mtu = bean.mtu
        if (!bean.certificate.isNullOrBlank() || !bean.tlsServerName.isNullOrBlank() || bean.tlsInsecure == true) {
            tls = SingBoxOptions.OpenVPNOutboundTLSOptions().apply {
                certificate = bean.certificate
                server_name = bean.tlsServerName
                insecure = bean.tlsInsecure
            }
        }
        bean.advancedJson?.trim()?.takeIf { it.startsWith("{") }?.let { raw ->
            JsonParser.parseString(raw).asJsonObject.entrySet().forEach { (key, value) ->
                _hack_config_map[key] = JavaUtil.gson.fromJson(value, Any::class.java)
            }
        }
    }
}
