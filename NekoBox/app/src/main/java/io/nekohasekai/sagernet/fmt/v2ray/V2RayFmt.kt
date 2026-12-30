package io.nekohasekai.sagernet.fmt.v2ray

import com.google.gson.Gson
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.ktx.*
import moe.matsuri.nb4a.SingBoxOptions.*
import moe.matsuri.nb4a.utils.NGUtil
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

data class VmessQRCode(
    var v: String = "",
    var ps: String = "",
    var add: String = "",
    var port: String = "",
    var id: String = "",
    var aid: String = "0",
    var scy: String = "",
    var net: String = "",
    var type: String = "",
    var host: String = "",
    var path: String = "",
    var tls: String = "",
    var sni: String = "",
    var alpn: String = "",
    var fp: String = "",
)

fun StandardV2RayBean.isTLS(): Boolean {
    return security == "tls"
}

fun StandardV2RayBean.setTLS(boolean: Boolean) {
    security = if (boolean) "tls" else ""
}

// The Mihomo-backed VLESS XHTTP outbound uses a Base64 ECHConfigList, not sing-box's PEM.
internal fun StandardV2RayBean.usesVlessXhttpEch() =
    isVLESS && !isX365 && (type == "xhttp" || type == "splithttp")

internal fun StandardV2RayBean.hasAutomaticVlessXhttpEch() =
    usesVlessXhttpEch() && isTLS() && realityPubKey.isNullOrBlank() &&
        enableECH == true && echConfig.isNullOrBlank()

internal fun String.isBase64EchConfigList() = isNotEmpty() && decodeBase64()?.base64() == this

internal fun StandardV2RayBean.canUseVlessEchUri(): Boolean {
    if (enableECH != true) return echConfig.isNullOrBlank()
    // Xray's `ech` maps to echConfigList; empty is accepted but does not enable ECH.
    // There is no portable spelling for a DNS lookup via the receiver's configured resolver.
    return usesVlessXhttpEch() && isTLS() && realityPubKey.isNullOrBlank() &&
        echConfig?.isBase64EchConfigList() == true
}

fun parseV2Ray(link: String): StandardV2RayBean {
    if (link.startsWith("x365://", true)) {
        return parseV2Ray("vless://" + link.substringAfter("://")).apply {
            if (uuid?.endsWith("#x365", true) != true) uuid = uuid.orEmpty() + "#x365"
            (this as VMessBean).alterId = -1
        }
    }
    // Base64 VMess legacy formats do not apply to standard VLESS credentials.
    if (link.startsWith("vmess://", true)) {
        if (!link.contains("?")) {
            try {
                return parseV2RayN(link)
            } catch (_: Exception) {
                // Parse exceptions can include the URI or decoded node configuration.
            }
        }
        try {
            return tryResolveVmess4Kitsunebi(link)
        } catch (_: Exception) {
            // Try the standard format below.
        }
    }

    // "std" format

    val bean = VMessBean().apply { if (link.startsWith("vless://")) alterId = -1 }
    val url = link.replace("vmess://", "https://").replace("vless://", "https://").toHttpUrl()

    if (url.password.isNotBlank()) {
        // https://github.com/v2fly/v2fly-github-io/issues/26 (rarely use)
        bean.serverAddress = url.host
        bean.serverPort = url.port
        bean.name = url.fragment

        var protocol = url.username
        bean.alterId = url.password.substringAfterLast('-').toInt()
        bean.uuid = url.password.substringBeforeLast('-')

        if (protocol.endsWith("+tls")) {
            bean.security = "tls"
            protocol = protocol.substring(0, protocol.length - 4)

            url.queryParameter("tlsServerName")?.let {
                if (it.isNotBlank()) {
                    bean.sni = it
                }
            }
        }
        bean.type = protocol

        when (protocol) {
//            "tcp" -> {
//                url.queryParameter("type")?.let { type ->
//                    if (type == "http") {
//                        bean.headerType = "http"
//                        url.queryParameter("host")?.let {
//                            bean.host = it
//                        }
//                    }
//                }
//            }
            "http" -> {
                url.queryParameter("path")?.let {
                    bean.path = it
                }
                url.queryParameter("host")?.let {
                    bean.host = it.split("|").joinToString(",")
                }
            }

            "ws" -> {
                url.queryParameter("path")?.let {
                    bean.path = it
                }
                url.queryParameter("host")?.let {
                    bean.host = it
                }
            }

            "grpc" -> {
                url.queryParameter("serviceName")?.let {
                    bean.path = it
                }
            }

            "httpupgrade" -> {
                url.queryParameter("path")?.let {
                    bean.path = it
                }
                url.queryParameter("host")?.let {
                    bean.host = it
                }
            }
        }
    } else {
        // also vless format
        bean.parseDuckSoft(url)
    }

    return bean
}

// https://github.com/XTLS/Xray-core/issues/91
fun StandardV2RayBean.parseDuckSoft(url: HttpUrl) {
    serverAddress = url.host
    serverPort = url.port
    name = url.fragment

    if (this is TrojanBean) {
        password = url.username
        mpw = url.queryParameter("mpw").orEmpty()
    } else {
        uuid = url.username
        if (isVLESS) vlessEncryption = url.queryParameter("encryption").orEmpty()
    }

    // not ducksoft fmt path
    if (url.pathSegments.size > 1 || url.pathSegments[0].isNotBlank()) {
        path = url.pathSegments.joinToString("/")
    }

    type = url.queryParameter("type")?.lowercase() ?: "tcp"
    if (type == "h2" || url.queryParameter("headerType") == "http") type = "http"
    if (type == "splithttp") type = "xhttp"

    security = url.queryParameter("security")
    if (security.isNullOrBlank()) {
        security = if (this is TrojanBean) "tls" else "none"
    }

    when (security) {
        "tls", "reality" -> {
            security = "tls"
            url.queryParameter("allowInsecure")?.let {
                allowInsecure = it == "1" || it == "true"
            }
            url.queryParameter("sni")?.let {
                sni = it
            }
            url.queryParameter("host")?.let {
                if (sni.isNullOrBlank()) sni = it
            }
            url.queryParameter("alpn")?.let {
                alpn = it
            }
            url.queryParameter("cert")?.let {
                certificates = it
            }
            url.queryParameter("pbk")?.let {
                realityPubKey = it
            }
            url.queryParameter("sid")?.let {
                realityShortId = it
            }
        }
    }

    when (type) {
        "http" -> {
            url.queryParameter("host")?.let {
                host = it
            }
            url.queryParameter("path")?.let {
                path = it
            }
        }

        "ws" -> {
            url.queryParameter("host")?.let {
                host = it
            }
            url.queryParameter("path")?.let {
                path = it
            }
            url.queryParameter("ed")?.let { ed ->
                wsMaxEarlyData = ed.toInt()

                url.queryParameter("eh")?.let {
                    earlyDataHeaderName = it
                }
            }
        }

        "grpc" -> {
            url.queryParameter("serviceName")?.let {
                path = it
            }
        }

        "httpupgrade" -> {
            url.queryParameter("host")?.let {
                host = it
            }
            url.queryParameter("path")?.let {
                path = it
            }
        }

        "xhttp" -> {
            url.queryParameter("host")?.let {
                host = it
            }
            url.queryParameter("path")?.let {
                path = it
            }
            url.queryParameter("mode")?.let {
                xhttpMode = it
            }
            url.queryParameter("extra")?.let {
                xhttpExtra = it
            }
            mergeBitbooXhttpParams(url)
        }
    }

    if (isVLESS) {
        // XTLS/Xray-core sharing proposal #716 §4.4.3 (`ech` -> echConfigList).
        val ech = url.queryParameter("ech").orEmpty()
        // An explicit NekoPro extension avoids treating other clients' empty `ech=` as enabled.
        if (url.queryParameter("neko-ech") == "auto" && usesVlessXhttpEch() && isTLS() &&
            realityPubKey.isNullOrBlank() && ech.isEmpty()
        ) enableECH = true
        if (ech.isNotEmpty()) {
            require(usesVlessXhttpEch() && isTLS() && realityPubKey.isNullOrBlank() && ech.isBase64EchConfigList()) {
                "Unsupported VLESS ECH configuration"
            }
            enableECH = true
            echConfig = ech
        }
    }

    // maybe from matsuri vmess exoprt
    if (this is VMessBean && !isVLESS) {
        url.queryParameter("encryption")?.let {
            encryption = it
        }
    }

    url.queryParameter("packetEncoding")?.let {
        when (it) {
            "packet", "packetaddr" -> packetEncoding = 1
            "xudp" -> packetEncoding = 2
        }
    }

    url.queryParameter("flow")?.let {
        if (isVLESS) {
            encryption = it.removeSuffix("-udp443")
        }
    }

    url.queryParameter("fp")?.let {
        utlsFingerprint = it
    }
}

// 不确定是谁的格式
private fun tryResolveVmess4Kitsunebi(server: String): VMessBean {
    // vmess://YXV0bzo1YWY1ZDBlYy02ZWEwLTNjNDMtOTNkYi1jYTMwMDg1MDNiZGJAMTgzLjIzMi41Ni4xNjE6MTIwMg
    // ?remarks=*%F0%9F%87%AF%F0%9F%87%B5JP%20-355%20TG@moon365free&obfsParam=%7B%22Host%22:%22183.232.56.161%22%7D&path=/v2ray&obfs=websocket&alterId=0

    var result = server.replace("vmess://", "")
    val indexSplit = result.indexOf("?")
    if (indexSplit > 0) {
        result = result.substring(0, indexSplit)
    }
    result = NGUtil.decode(result)

    val arr1 = result.split('@')
    if (arr1.count() != 2) {
        throw IllegalStateException("invalid kitsunebi format")
    }
    val arr21 = arr1[0].split(':')
    val arr22 = arr1[1].split(':')
    if (arr21.count() != 2) {
        throw IllegalStateException("invalid kitsunebi format")
    }

    return VMessBean().apply {
        serverAddress = arr22[0]
        serverPort = NGUtil.parseInt(arr22[1])
        uuid = arr21[1]
        encryption = arr21[0]
        if (indexSplit < 0) return@apply

        val url = ("https://localhost/path?" + server.substringAfter("?")).toHttpUrl()
        url.queryParameter("remarks")?.apply { name = this }
        url.queryParameter("alterId")?.apply { alterId = this.toInt() }
        url.queryParameter("path")?.apply { path = this }
        url.queryParameter("tls")?.apply {
            if (this == "1" || this.equals("true", ignoreCase = true) || this.equals("tls", ignoreCase = true)) {
                security = "tls"
            }
        }
        url.queryParameter("allowInsecure")
            ?.apply { if (this == "1" || this == "true") allowInsecure = true }
        url.queryParameter("obfs")?.apply {
            type = this.replace("websocket", "ws").replace("none", "tcp")
            if (type == "ws") {
                url.queryParameter("obfsParam")?.apply {
                    if (this.startsWith("{")) {
                        host = JSONObject(this).getStr("Host")
                    } else if (security == "tls") {
                        sni = this
                    }
                }
            }
        }
    }
}

// SagerNet's
// Do not support some format and then throw exception
fun parseV2RayN(link: String): VMessBean {
    val result = requireNotNull(link.substringAfter("://").decodeBase64()) { "Invalid VMess Base64" }.utf8()
    if (result.contains("= vmess")) {
        return parseCsvVMess(result)
    }
    val bean = VMessBean()
    val vmessQRCode = Gson().fromJson(result, VmessQRCode::class.java)

    // Although VmessQRCode fields are non null, looks like Gson may still create null fields
    if (vmessQRCode.add.isNullOrEmpty()
        || vmessQRCode.port.isNullOrEmpty()
        || vmessQRCode.id.isNullOrEmpty()
        || vmessQRCode.net.isNullOrEmpty()
    ) {
        throw Exception("invalid VmessQRCode")
    }

    bean.name = vmessQRCode.ps
    bean.serverAddress = vmessQRCode.add
    bean.serverPort = vmessQRCode.port.toIntOrNull()
    bean.encryption = vmessQRCode.scy
    bean.uuid = vmessQRCode.id
    bean.alterId = vmessQRCode.aid.toIntOrNull()
    bean.type = vmessQRCode.net
    bean.host = vmessQRCode.host
    bean.path = vmessQRCode.path
    val headerType = vmessQRCode.type

    when (bean.type) {
        "tcp" -> {
            if (headerType == "http") {
                bean.type = "http"
            }
        }
    }
    when (vmessQRCode.tls) {
        "tls", "reality" -> {
            bean.security = "tls"
            bean.sni = vmessQRCode.sni
            if (bean.sni.isNullOrBlank()) bean.sni = bean.host
            bean.alpn = vmessQRCode.alpn
            bean.utlsFingerprint = vmessQRCode.fp
        }
    }

    return bean
}

private fun parseCsvVMess(csv: String): VMessBean {

    val args = csv.split(",")

    val bean = VMessBean()

    bean.serverAddress = args[1]
    bean.serverPort = args[2].toInt()
    bean.encryption = args[3]
    bean.uuid = args[4].replace("\"", "")

    args.subList(5, args.size).forEach {

        when {
            it == "over-tls=true" -> bean.security = "tls"
            it.startsWith("tls-host=") -> bean.host = it.substringAfter("=")
            it.startsWith("obfs=") -> bean.type = it.substringAfter("=")
            it.startsWith("obfs-path=") || it.contains("Host:") -> {
                runCatching {
                    bean.path = it.substringAfter("obfs-path=\"").substringBefore("\"obfs")
                }
                runCatching {
                    bean.host = it.substringAfter("Host:").substringBefore("[")
                }

            }

        }

    }

    return bean

}

fun VMessBean.toV2rayN(): String {
    val bean = this
    return "vmess://" + VmessQRCode().apply {
        v = "2"
        ps = bean.name!!
        add = bean.serverAddress!!
        port = bean.serverPort.toString()
        id = bean.uuid!!
        aid = bean.alterId.toString()
        net = bean.type!!
        host = bean.host!!
        path = bean.path!!

        when (net) {
            "http" -> {
                if (!isTLS()) {
                    type = "http"
                    net = "tcp"
                }
            }
        }

        if (isTLS()) {
            tls = "tls"
            if (bean.realityPubKey!!.isNotBlank()) {
                tls = "reality"
            }
        }

        scy = bean.encryption!!
        sni = bean.sni!!
        alpn = bean.alpn!!.replace("\n", ",")
        fp = bean.utlsFingerprint!!
    }.let {
        Gson().toJson(it).encodeUtf8().base64()
    }
}

fun StandardV2RayBean.toUriVMessVLESSTrojan(isTrojan: Boolean, allowNekoEch: Boolean = false): String {
    // VMess
    if (this is VMessBean && !isVLESS) {
        return toV2rayN()
    }

    // VLESS & Trojan (ducksoft fmt)
    val autoEch = allowNekoEch && hasAutomaticVlessXhttpEch()
    if (isVLESS && !autoEch && !canUseVlessEchUri()) return ""
    val normalizedType = if (type == "splithttp") "xhttp" else type
    val builder = linkBuilder()
        .username(if (this is TrojanBean) password!! else uuid!!)
        .host(serverAddress!!)
        .port(serverPort!!)
        .addQueryParameter("type", normalizedType)

    if (this is TrojanBean && !mpw.isNullOrBlank()) builder.addQueryParameter("mpw", mpw)

    if (isVLESS) {
        builder.addQueryParameter("encryption", vlessEncryption?.takeIf { it.isNotBlank() } ?: "none")
        if (encryption != "auto") builder.addQueryParameter("flow", encryption)
    }

    when (normalizedType) {
        "tcp" -> {}
        "ws", "http", "httpupgrade" -> {
            if (host!!.isNotBlank()) {
                builder.addQueryParameter("host", host!!)
            }
            if (path!!.isNotBlank()) {
                builder.addQueryParameter("path", path!!)
            }
            if (normalizedType == "ws") {
                if (wsMaxEarlyData!! > 0) {
                    builder.addQueryParameter("ed", "$wsMaxEarlyData")
                    if (earlyDataHeaderName!!.isNotBlank()) {
                        builder.addQueryParameter("eh", earlyDataHeaderName!!)
                    }
                }
            } else if (normalizedType == "http" && !isTLS()) {
                builder.setQueryParameter("type", "tcp")
                builder.addQueryParameter("headerType", "http")
            }
        }

        "grpc" -> {
            if (path!!.isNotBlank()) {
                builder.setQueryParameter("serviceName", path!!)
            }
        }

        "xhttp" -> {
            if (host!!.isNotBlank()) {
                builder.addQueryParameter("host", host!!)
            }
            if (path!!.isNotBlank()) {
                builder.addQueryParameter("path", path!!)
            }
            if (!xhttpMode.isNullOrBlank()) {
                builder.addQueryParameter("mode", xhttpMode!!)
            }
            if (!xhttpExtra.isNullOrBlank()) {
                builder.addQueryParameter("extra", xhttpExtra!!)
            }
        }
    }

    if (security!!.isNotBlank() && security != "none") {
        builder.addQueryParameter("security", security!!)
        when (security) {
            "tls" -> {
                if (sni!!.isNotBlank()) {
                    builder.addQueryParameter("sni", sni!!)
                }
                if (alpn!!.isNotBlank()) {
                    builder.addQueryParameter("alpn", alpn!!.replace("\n", ","))
                }
                if (certificates!!.isNotBlank()) {
                    builder.addQueryParameter("cert", certificates!!)
                }
                if (allowInsecure!!) {
                    builder.addQueryParameter("allowInsecure", "1")
                }
                if (utlsFingerprint!!.isNotBlank()) {
                    builder.addQueryParameter("fp", utlsFingerprint!!)
                }
                if (autoEch) builder.addQueryParameter("neko-ech", "auto")
                else if (isVLESS && enableECH == true) {
                    builder.addQueryParameter("ech", echConfig)
                }
                if (realityPubKey!!.isNotBlank()) {
                    builder.setQueryParameter("security", "reality")
                    builder.addQueryParameter("pbk", realityPubKey!!)
                    builder.addQueryParameter("sid", realityShortId)
                }
            }
        }
    }

    when (packetEncoding) {
        1 -> {
            builder.addQueryParameter("packetEncoding", "packetaddr")
        }

        2 -> {
            builder.addQueryParameter("packetEncoding", "xudp")
        }
    }

    if (name!!.isNotBlank()) {
        builder.encodedFragment(name!!.urlSafe())
    }

    return builder.toLink(if (isTrojan) "trojan" else "vless")
}

private fun StandardV2RayBean.mergeBitbooXhttpParams(url: HttpUrl) {
    val extraHeaders = linkedMapOf<String, String>()
    url.queryParameter("psk")?.trim()?.takeIf { it.isNotEmpty() }?.let { extraHeaders["x-bitboo-psk"] = it }
    url.queryParameter("route")?.trim()?.takeIf { it.isNotEmpty() }?.let { extraHeaders["x-bitboo-route"] = it }
    url.queryParameter("header")?.trim()?.takeIf { it.isNotEmpty() }?.let { extraHeaders["x-bitboo-header"] = it }
    if (extraHeaders.isEmpty()) return
    val root = runCatching {
        if (xhttpExtra.isNullOrBlank()) com.google.gson.JsonObject()
        else com.google.gson.JsonParser.parseString(xhttpExtra).asJsonObject
    }.getOrElse { com.google.gson.JsonObject() }
    val headerObj = root.getAsJsonObject("headers") ?: com.google.gson.JsonObject().also { root.add("headers", it) }
    for ((k, v) in extraHeaders) headerObj.addProperty(k, v)
    xhttpExtra = root.toString()
}

fun buildSingBoxOutboundStreamSettings(bean: StandardV2RayBean): V2RayTransportOptions? {
    when (bean.type) {
        "tcp" -> {
            return null
        }

        "ws" -> {
            return V2RayTransportOptions_WebsocketOptions().apply {
                type = "ws"
                headers = mutableMapOf()

                if (bean.host!!.isNotBlank()) {
                    headers["Host"] = bean.host!!
                }

                if (bean.path!!.contains("?ed=")) {
                    path = bean.path!!.substringBefore("?ed=")
                    max_early_data = bean.path!!.substringAfter("?ed=").toIntOrNull() ?: 2048
                    early_data_header_name = "Sec-WebSocket-Protocol"
                } else {
                    path = bean.path!!.takeIf { it.isNotBlank() } ?: "/"
                }

                if (bean.wsMaxEarlyData!! > 0) {
                    max_early_data = bean.wsMaxEarlyData
                }

                if (bean.earlyDataHeaderName!!.isNotBlank()) {
                    early_data_header_name = bean.earlyDataHeaderName!!
                }
            }
        }

        "http" -> {
            return V2RayTransportOptions_HTTPOptions().apply {
                type = "http"
                if (!bean.isTLS()) method = "GET" // v2ray tcp header
                if (bean.host!!.isNotBlank()) {
                    host = bean.host!!.split(",")
                }
                path = bean.path!!.takeIf { it.isNotBlank() } ?: "/"
            }
        }

        "quic" -> {
            return V2RayTransportOptions().apply {
                type = "quic"
            }
        }

        "grpc" -> {
            return V2RayTransportOptions_GRPCOptions().apply {
                type = "grpc"
                service_name = bean.path
            }
        }

        "xhttp", "splithttp" -> {
            return V2RayTransportOptions().apply {
                type = "xhttp"
                _hack_config_map["mode"] = bean.xhttpMode?.takeIf { it.isNotBlank() } ?: "auto"
                _hack_config_map["path"] = bean.path?.takeIf { it.isNotBlank() } ?: "/"
                bean.host?.takeIf { it.isNotBlank() }?.let { _hack_config_map["host"] = it }
                if (!bean.xhttpExtra.isNullOrBlank()) {
                    val extra = com.google.gson.JsonParser.parseString(bean.xhttpExtra).asJsonObject
                    val allowed = setOf(
                        "download", "xmux", "headers", "x_padding_bytes", "no_grpc_header", "no_sse_header",
                        "sc_max_each_post_bytes", "sc_min_posts_interval_ms", "sc_max_buffered_posts",
                        "sc_stream_up_server_secs", "server_max_header_bytes", "x_padding_obfs_mode",
                        "x_padding_key", "x_padding_header", "x_padding_placement", "x_padding_method",
                        "uplink_http_method", "session_placement", "session_key", "session_id_table",
                        "session_id_length", "congestion_controller", "cwnd", "seq_placement", "seq_key",
                        "uplink_data_placement", "uplink_data_key", "uplink_chunk_size",
                    )
                    for ((key, value) in extra.entrySet()) if (key in allowed) {
                        _hack_config_map[key] = Gson().fromJson(value, Any::class.java)
                    }
                }
            }
        }

        "httpupgrade" -> {
            return V2RayTransportOptions_HTTPUpgradeOptions().apply {
                type = "httpupgrade"
                host = bean.host
                path = bean.path
            }
        }
    }

    return null
}

fun buildSingBoxOutboundTLS(bean: StandardV2RayBean): OutboundTLSOptions? =
    buildSingBoxOutboundTLS(bean, if (bean.security == "tls" && bean.allowInsecure != true) DataStore.globalAllowInsecure else false)

private fun buildSingBoxOutboundTLS(bean: StandardV2RayBean, globalAllowInsecure: Boolean): OutboundTLSOptions? {
    if (bean.security != "tls") return null
    return OutboundTLSOptions().apply {
        enabled = true
        insecure = bean.allowInsecure!! || globalAllowInsecure
        if (bean.sni!!.isNotBlank()) server_name = bean.sni!!
        if (bean.alpn!!.isNotBlank()) alpn = bean.alpn!!.listByLineOrComma()
        if (bean.certificates!!.isNotBlank()) certificate = bean.certificates!!
        var fp = bean.utlsFingerprint
        if (bean.realityPubKey!!.isNotBlank()) {
            reality = OutboundRealityOptions().apply {
                enabled = true
                public_key = bean.realityPubKey!!
                short_id = bean.realityShortId
            }
            if (fp.isNullOrBlank()) fp = "chrome"
        }
        if (fp!!.isNotBlank()) {
            utls = OutboundUTLSOptions().apply {
                enabled = true
                fingerprint = fp
            }
        }
        if (bean.enableECH!!) {
            ech = OutboundECHOptions().apply {
                enabled = true
                if (bean.echConfig!!.isNotBlank()) {
                    config = bean.echConfig!!.lines()
                }
            }
        }
    }
}

fun buildSingBoxOutboundStandardV2RayBean(bean: StandardV2RayBean): Outbound =
    buildSingBoxOutboundStandardV2RayBean(bean,
        if (bean.security == "tls" && bean.allowInsecure != true) DataStore.globalAllowInsecure else false)

internal fun buildSingBoxOutboundStandardV2RayBean(
    bean: StandardV2RayBean, globalAllowInsecure: Boolean,
): Outbound {
    when (bean) {
        is HttpBean -> {
            return Outbound_HTTPOptions().apply {
                type = "http"
                server = bean.serverAddress
                server_port = bean.serverPort
                username = bean.username
                password = bean.password
                tls = buildSingBoxOutboundTLS(bean, globalAllowInsecure)
            }
        }

        is VMessBean -> {
            if (bean.isVLESS) {
                if (!bean.isX365 && !bean.isBitboo && (bean.type == "xhttp" || bean.type == "splithttp")) {
                    return Outbound_VLESSXHTTPOptions().apply {
                        type = "vless_xhttp"
                        server = bean.serverAddress
                        server_port = bean.serverPort
                        uuid = bean.uuid
                        if (bean.encryption!!.isNotBlank() && bean.encryption != "auto") {
                            flow = bean.encryption
                        }
                        when (bean.packetEncoding) {
                            0 -> packet_encoding = ""
                            1 -> packet_encoding = "packetaddr"
                            2 -> packet_encoding = "xudp"
                        }
                        tls = bean.security == "tls"
                        server_name = bean.sni
                        var fp = bean.utlsFingerprint?.trim()
                        if (!bean.realityPubKey.isNullOrBlank()) {
                            reality_public_key = bean.realityPubKey
                            reality_short_id = bean.realityShortId
                            if (fp.isNullOrBlank()) fp = "chrome"
                        }
                        if (!fp.isNullOrBlank()) {
                            val isCertSha256Hex = fp.length == 64 && fp.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                            if (isCertSha256Hex) {
                                fingerprint = fp
                                if (!bean.realityPubKey.isNullOrBlank()) {
                                    client_fingerprint = "chrome"
                                }
                            } else {
                                client_fingerprint = fp
                            }
                        }
                        if (!bean.alpn.isNullOrBlank()) {
                            alpn = bean.alpn!!.listByLineOrComma()
                        }
                        if (!bean.certificates.isNullOrBlank()) {
                            certificate = bean.certificates
                        }
                        if (bean.enableECH == true) {
                            ech_enabled = true
                            if (!bean.echConfig.isNullOrBlank()) {
                                ech_config = bean.echConfig
                            }
                        }
                        skip_cert_verify = bean.allowInsecure == true || globalAllowInsecure
                        xhttp_path = bean.path
                        xhttp_host = bean.host
                        if (!bean.xhttpMode.isNullOrBlank()) {
                            xhttp_mode = bean.xhttpMode
                        }
                        if (!bean.xhttpExtra.isNullOrBlank()) {
                            xhttp_extra = bean.xhttpExtra
                        }
                        udp = true
                    }
                }
                return Outbound_VLESSOptions().apply {
                    type = "vless"
                    if (!bean.vlessEncryption.isNullOrBlank() && bean.vlessEncryption != "none") {
                        _hack_config_map["encryption"] = bean.vlessEncryption
                    }
                    server = bean.serverAddress
                    server_port = bean.serverPort
                    uuid = bean.uuid
                    if (bean.encryption!!.isNotBlank() && bean.encryption != "auto") {
                        flow = bean.encryption
                    }
                    when (bean.packetEncoding) {
                        0 -> packet_encoding = ""
                        1 -> packet_encoding = "packetaddr"
                        2 -> packet_encoding = "xudp"
                    }
                    tls = buildSingBoxOutboundTLS(bean, globalAllowInsecure)
                    transport = buildSingBoxOutboundStreamSettings(bean)
                }
            }
            return Outbound_VMessOptions().apply {
                type = "vmess"
                server = bean.serverAddress
                server_port = bean.serverPort
                uuid = bean.uuid
                alter_id = bean.alterId
                security = bean.encryption!!.takeIf { it.isNotBlank() } ?: "auto"
                when (bean.packetEncoding) {
                    0 -> packet_encoding = ""
                    1 -> packet_encoding = "packetaddr"
                    2 -> packet_encoding = "xudp"
                }
                tls = buildSingBoxOutboundTLS(bean, globalAllowInsecure)
                transport = buildSingBoxOutboundStreamSettings(bean)
            }
        }

        is TrojanBean -> {
            return Outbound_TrojanOptions().apply {
                type = "trojan"
                if (!bean.mpw.isNullOrBlank()) {
                    _hack_config_map["mpw"] = bean.mpw
                }
                server = bean.serverAddress
                server_port = bean.serverPort
                password = bean.password
                tls = buildSingBoxOutboundTLS(bean, globalAllowInsecure)
                transport = buildSingBoxOutboundStreamSettings(bean)
            }
        }

        else -> throw IllegalStateException("can't reach")
    }
}
