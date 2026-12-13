package io.nekohasekai.sagernet.fmt.shadowsocksr

import com.google.common.io.BaseEncoding
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import moe.matsuri.nb4a.SingBoxOptions
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale

private val base64 = BaseEncoding.base64Url().omitPadding()
private fun encode(value: String) = base64.encode(value.toByteArray())
private fun decode(value: String): String = String(base64.decode(
    value.trimEnd('=').replace('+', '-').replace('/', '_'),
), Charsets.UTF_8)

private fun normalizeNetwork(value: String?): String = when (value?.trim()?.lowercase(Locale.ROOT)) {
    null, "", "tcp,udp", "udp,tcp" -> ""
    "tcp" -> "tcp"
    "udp" -> "udp"
    else -> error("Invalid ShadowsocksR network")
}

fun parseShadowsocksR(url: String): ShadowsocksRBean {
    require(url.trim().startsWith("ssr://", ignoreCase = true)) { "Invalid ShadowsocksR scheme" }
    val payload = decode(url.trim().substringAfter("://"))
    val fields = payload.substringBefore("/?").split(':')
    require(fields.size >= 6) { "Invalid ShadowsocksR link" }
    val server = fields.dropLast(5).joinToString(":").removeSurrounding("[", "]")
    val endpoint = fields.takeLast(5)
    val port = endpoint[0].toIntOrNull()
    require(server.isNotBlank() && port != null && port in 1..65535) { "Invalid ShadowsocksR endpoint" }
    val params = "https://localhost/?${payload.substringAfter("/?", "")}".toHttpUrl()
    return ShadowsocksRBean().apply {
        serverAddress = server
        serverPort = port
        protocol = endpoint[1]
        method = endpoint[2]
        obfs = endpoint[3]
        password = decode(endpoint[4])
        obfsParam = params.queryParameter("obfsparam")?.let(::decode)
        protocolParam = params.queryParameter("protoparam")?.let(::decode)
        name = params.queryParameter("remarks")?.let(::decode)
        network = normalizeNetwork(params.queryParameter("network"))
    }.applyDefaultValues()
}

fun ShadowsocksRBean.toUri(): String {
    val host = serverAddress.orEmpty().removeSurrounding("[", "]")
    val endpoint = if (':' in host) "[$host]" else host
    val params = listOf(
        "obfsparam=${encode(obfsParam.orEmpty())}",
        "protoparam=${encode(protocolParam.orEmpty())}",
        "remarks=${encode(name.orEmpty())}",
    ) + normalizeNetwork(network).takeIf { it.isNotEmpty() }?.let { listOf("network=$it") }.orEmpty()
    return "ssr://" + encode(
        "$endpoint:$serverPort:$protocol:$method:$obfs:${encode(password.orEmpty())}/?${params.joinToString("&")}",
    )
}

internal fun parseClashShadowsocksR(proxy: Map<*, *>): ShadowsocksRBean {
    fun field(name: String) = (proxy[name] ?: proxy[name.replace('-', '_')])?.toString()
    val port = field("port")?.trim()?.toIntOrNull()
    require(port != null && port in 1..65535) { "Invalid ShadowsocksR port" }
    val address = field("server")?.trim().orEmpty().removeSurrounding("[", "]")
    require(address.isNotBlank()) { "Missing ShadowsocksR server" }
    val network = when (val value = proxy["network"]) {
        is List<*> -> value.joinToString(",") { it.toString().trim() }
        else -> value?.toString()
    }
    return ShadowsocksRBean().apply {
        name = field("name")
        serverAddress = address
        serverPort = port
        method = field("cipher") ?: field("method")
        password = field("password")
        protocol = field("protocol")
        protocolParam = field("protocol-param")
        obfs = field("obfs")
        obfsParam = field("obfs-param")
        // Clash/Mihomo SSR defaults to TCP unless UDP is explicitly enabled.
        this.network = if (network != null) normalizeNetwork(network) else when (field("udp")?.trim()?.lowercase(Locale.ROOT)) {
            "1", "true" -> ""
            null, "0", "false" -> "tcp"
            else -> error("Invalid ShadowsocksR UDP flag")
        }
    }.applyDefaultValues()
}

fun buildSingBoxOutboundShadowsocksRBean(bean: ShadowsocksRBean) =
    SingBoxOptions.Outbound_ShadowsocksROptions().apply {
        type = "shadowsocksr"
        server = bean.serverAddress
        server_port = bean.serverPort
        method = bean.method
        password = bean.password
        protocol = bean.protocol
        protocol_param = bean.protocolParam
        obfs = bean.obfs
        obfs_param = bean.obfsParam
        network = normalizeNetwork(bean.network).takeIf { it.isNotEmpty() }
    }
