package moe.matsuri.nb4a.proxy.config

import com.google.gson.JsonParser
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import java.net.URI
import java.net.URLDecoder

/** Heysocks' private encrypted TCP protocol, NOT the VLESS HTTP transport. */
object HeysocksImport {
    fun fromClash(proxy: Map<*, *>): XhttpBean {
        fun str(key: String) = proxy[key]?.toString().orEmpty()
        var server = ""
        var port = 443
        val gateway = str("gateway")
        if (gateway.isNotBlank()) {
            val colon = gateway.lastIndexOf(':')
            require(colon > 0) { "Invalid XHTTP gateway" }
            server = gateway.substring(0, colon).trim(' ', '[', ']')
            port = gateway.substring(colon + 1).trim().toIntOrNull() ?: error("Invalid XHTTP gateway port")
        }
        if (server.isBlank()) {
            server = str("gateway-server")
            port = str("gateway-port").toIntOrNull() ?: 443
        }
        if (server.isBlank()) {
            server = str("server")
            port = str("port").toIntOrNull() ?: 443
        }
        require(server.isNotBlank() && port in 1..65535) { "Invalid XHTTP server" }
        return XhttpBean().apply {
            serverAddress = server
            serverPort = port
            name = str("name")
            this.password = str("password")
            sess = str("sess").ifBlank { (proxy["fake-net"] as? Map<*, *>)?.get("tcp")?.toString().orEmpty() }
            auth = str("auth")
            uuid = str("uuid")
            paddingLen = str("padding-len").ifBlank { "8-64" }
            landingServer = str(if (proxy.containsKey("landing-server")) "landing-server" else "server")
            landingPort = str(if (proxy.containsKey("landing-port")) "landing-port" else "port").toIntOrNull() ?: 0
            outboundExtraJson = str("outbound-extra").also {
                require(it.isBlank() || runCatching { JsonParser.parseString(it).isJsonObject }.getOrDefault(false)) {
                    "Invalid XHTTP outbound-extra object"
                }
            }
            initializeDefaultValues()
        }
    }

    fun parseLink(link: String): XhttpBean {
        val uri = try { URI(link) } catch (_: Exception) { error("Invalid XHTTP node link") }
        require(uri.scheme.lowercase() in setOf("xhttp", "heysocks") && !uri.host.isNullOrBlank()) {
            "Invalid XHTTP node link"
        }
        fun decode(value: String) = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        val query = uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            val pair = it.split('=', limit = 2)
            decode(pair[0]) to decode(pair.getOrElse(1) { "" })
        }
        return fromClash(mapOf(
            "server" to uri.host.trim('[', ']'), "port" to if (uri.port < 0) 443 else uri.port,
            "name" to decode(uri.rawFragment.orEmpty()), "password" to query["password"].orEmpty(),
            "sess" to (query["sess"] ?: query["fake_net_tcp"]).orEmpty(),
            "auth" to (query["auth"] ?: query["token"]).orEmpty(),
        )).apply {
            uuid = query["uuid"].orEmpty()
            paddingLen = query["padding_len"] ?: "8-64"
            landingServer = query["landing_server"].orEmpty()
            landingPort = query["landing_port"]?.toIntOrNull() ?: 0
            outboundExtraJson = query["outbound_extra"].orEmpty()
            customOutboundJson = query["custom_outbound"].orEmpty()
            customConfigJson = query["custom_config"].orEmpty()
        }
    }
}
