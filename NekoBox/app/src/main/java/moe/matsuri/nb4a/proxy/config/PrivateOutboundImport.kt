package moe.matsuri.nb4a.proxy.config

import moe.matsuri.nb4a.utils.JavaUtil.gson
import java.net.URI
import java.net.URLDecoder

/** Private protocols use the existing raw-outbound record; no database type migration. */
object PrivateOutboundImport {
    fun fromClash(proxy: Map<*, *>): ConfigBean {
        val type = proxy["type"]?.toString()?.lowercase() ?: error("Missing private protocol type")
        require(type == "ninja" || type == "oppa") { "Unsupported private protocol" }
        fun value(vararg keys: String): Any? = keys.firstNotNullOfOrNull { proxy[it] }
        fun string(vararg keys: String): String? = value(*keys)?.toString()
        fun bool(vararg keys: String): Boolean? = value(*keys)?.let {
            when (it.toString().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> throw IllegalArgumentException("Invalid private protocol boolean")
            }
        }
        val server = string("server")?.takeIf { it.isNotBlank() }
            ?: error("Missing private protocol server")
        val port = string("server_port", "port")?.toIntOrNull()
        require(port != null && port in 1..65535) { "Invalid private protocol port" }
        val out = linkedMapOf<String, Any>("type" to type, "server" to server, "server_port" to port)
        fun copy(target: String, vararg keys: String) { value(*keys)?.let { out[target] = it } }
        copy("password", "password")
        if (type == "ninja") {
            copy("method", "method")
            copy("node_password", "node_password", "node-password")
            bool("tls")?.let { out["tls"] = it }
            copy("servername", "servername", "sni")
            bool("skip_cert_verify", "skip-cert-verify")?.let { out["skip_cert_verify"] = it }
            copy("client_fingerprint", "client_fingerprint", "client-fingerprint")
            copy("network", "network")
            // Clash `udp` is only an advertised capability; Ninja's wire/core is TCP-only.
            // Do not emit an unknown `udp` option or claim UDP support.
            bool("pass")?.let { out["pass"] = it }
            // Preserve header spelling, path bytes, zero padding and explicit false flags.
            for ((target, aliases) in mapOf(
                "ws_options" to arrayOf("ws_options", "ws-opts"),
                "pass_options" to arrayOf("pass_options", "pass-opts"),
            )) {
                value(*aliases)?.let {
                    require(it is Map<*, *>) { "Invalid private protocol options" }
                    out[target] = it
                }
            }
            require(out["method"] is String && out["password"] is String && out["node_password"] is String) {
                "Incomplete Ninja credentials"
            }
            require(out["network"] == null || out["network"] in listOf("tcp", "ws")) { "Invalid Ninja network" }
        } else {
            require(!string("password").isNullOrEmpty()) { "Missing Oppa password" }
            val preConnect = string("pre_connect", "pre-connect", "preconnect")?.toIntOrNull() ?: 8
            require(preConnect in 0..64) { "Invalid Oppa pre-connect count" }
            out["pre_connect"] = preConnect
            copy("pin_cert_sha256", "pin_cert_sha256", "pin-sha256", "pin_sha256")
            out["tls"] = linkedMapOf<String, Any>("enabled" to true).apply {
                string("servername", "sni")?.let { put("server_name", it) }
                bool("skip-cert-verify", "insecure")?.let { put("insecure", it) }
            }
        }
        return ConfigBean().apply {
            this.type = 1
            config = gson.toJson(out)
            name = string("name", "tag")
            initializeDefaultValues()
        }
    }

    /** Node links only: provider API credentials are not node credentials. */
    fun parseOppaNode(link: String): ConfigBean {
        val uri = try { URI(link) } catch (_: Exception) { error("Invalid Oppa node link") }
        require(uri.scheme.equals("oppa", true) && !uri.host.isNullOrBlank() && uri.port in 1..65535) {
            "Invalid Oppa node link"
        }
        fun decode(value: String) = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        val query = uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            val pair = it.split('=', limit = 2)
            decode(pair[0]) to decode(pair.getOrElse(1) { "" })
        }
        return fromClash(linkedMapOf<String, Any>(
            "type" to "oppa", "server" to uri.host.trim('[', ']'), "port" to uri.port,
            "password" to decode(uri.rawUserInfo.orEmpty()), "name" to decode(uri.rawFragment.orEmpty()),
        ).apply { putAll(query) })
    }
}
