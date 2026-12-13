package io.nekohasekai.sagernet.fmt.shadowsocks

import io.nekohasekai.sagernet.ktx.*
import moe.matsuri.nb4a.SingBoxOptions
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

private fun String.decodeShadowsocksBase64(): String =
    requireNotNull(decodeBase64()) { "Invalid Shadowsocks Base64" }.utf8()

fun ShadowsocksBean.fixPluginName() {
    if (plugin!!.startsWith("simple-obfs")) {
        plugin = plugin!!.replaceFirst("simple-obfs", "obfs-local")
    }
}

fun parseShadowsocks(url: String): ShadowsocksBean {

    if (url.substringBefore("#").contains("@")) {
        var link = url.replace("ss://", "https://").toHttpUrlOrNull() ?: error(
            "invalid ss-android link ${url.redactLink()}"
        )

        if (link.username.isBlank()) { // fix justmysocks's shit link
            link = (("https://" + url.substringAfter("ss://")
                .substringBefore("#")
                .decodeShadowsocksBase64()).toHttpUrlOrNull()
                ?: error("invalid jms link ${url.redactLink()}")
                    ).newBuilder().fragment(url.substringAfter("#", "")).build()
        }

        // ss-android style

        if (link.password.isNotBlank()) {
            return ShadowsocksBean().apply {
                serverAddress = link.host
                serverPort = link.port
                method = link.username
                password = link.password
                plugin = link.queryParameter("plugin") ?: ""
                name = link.fragment
                fixPluginName()
            }
        }

        val methodAndPswd = link.username.decodeShadowsocksBase64()

        return ShadowsocksBean().apply {
            serverAddress = link.host
            serverPort = link.port
            method = methodAndPswd.substringBefore(":")
            password = methodAndPswd.substringAfter(":")
            plugin = link.queryParameter("plugin") ?: ""
            name = link.fragment
            fixPluginName()
        }
    } else {
        // v2rayN style
        var v2Url = url

        if (v2Url.contains("#")) v2Url = v2Url.substringBefore("#")

        val link = ("https://" + v2Url.substringAfter("ss://")
            .decodeShadowsocksBase64()).toHttpUrlOrNull() ?: error("invalid v2rayN link ${url.redactLink()}")

        return ShadowsocksBean().apply {
            serverAddress = link.host
            serverPort = link.port
            method = link.username
            password = link.password
            plugin = ""
            val remarks = url.substringAfter("#", "").unUrlSafe()
            if (remarks.isNotBlank()) name = remarks
        }
    }

}

fun ShadowsocksBean.toUri(): String {

    val encoded = "$method:$password".encodeUtf8().base64Url().trimEnd('=')
    val builder = linkBuilder().username(encoded)
        .host(serverAddress!!)
        .port(serverPort!!)

    if (plugin!!.isNotBlank()) {
        builder.addQueryParameter("plugin", plugin)
    }

    if (name!!.isNotBlank()) {
        builder.encodedFragment(name!!.urlSafe())
    }

    return builder.toLink("ss").replace("$serverPort/", "$serverPort")

}

fun JSONObject.parseShadowsocks(): ShadowsocksBean {
    return ShadowsocksBean().apply {
        serverAddress = getStr("server")
        serverPort = getIntNya("server_port")
        password = getStr("password")
        method = getStr("method")
        name = optString("remarks", "")

        val pId = getStr("plugin")
        if (!pId.isNullOrBlank()) {
            val pOpts = optString("plugin_opts", "")
            plugin = if (pOpts.isNotBlank()) "$pId;$pOpts" else pId
        }
    }
}

fun buildSingBoxOutboundShadowsocksBean(bean: ShadowsocksBean): SingBoxOptions.Outbound_ShadowsocksOptions {
    return SingBoxOptions.Outbound_ShadowsocksOptions().apply {
        type = "shadowsocks"
        server = bean.serverAddress
        server_port = bean.serverPort
        password = bean.password
        method = bean.method
        if (!bean.plugin.isNullOrBlank()) {
            val rawPlugin = bean.plugin!!
            plugin = rawPlugin.substringBefore(";").trim()
            plugin_opts = rawPlugin.substringAfter(";", "").takeIf { it.isNotBlank() }
            if (plugin == "none" || plugin.isNullOrBlank()) {
                plugin = null
                plugin_opts = null
            }
        }
    }
}
