package io.nekohasekai.sagernet.fmt.openconnect

import moe.matsuri.nb4a.SingBoxOptions

fun buildSingBoxEndpointOpenConnectBean(bean: OpenConnectBean): SingBoxOptions.Endpoint_OpenConnectOptions {
    require(!bean.serverAddress.isNullOrBlank()) { "OpenConnect server is required" }
    val port = bean.serverPort ?: error("OpenConnect port is required")
    require(port in 1..65535) { "OpenConnect port is invalid" }
    return SingBoxOptions.Endpoint_OpenConnectOptions().apply {
        val host = bean.serverAddress!!.let { if (it.contains(":") && !it.startsWith("[")) "[$it]" else it }
        type = "openconnect"; server = "https://$host:$port"; flavor = bean.flavor; username = bean.username; password = bean.password; no_udp = bean.noUdp; mtu = bean.mtu
        if (!bean.tlsServerName.isNullOrBlank() || bean.tlsInsecure == true) tls = SingBoxOptions.OpenConnectTLSOptions().apply { server_name = bean.tlsServerName; insecure = bean.tlsInsecure }
    }
}
