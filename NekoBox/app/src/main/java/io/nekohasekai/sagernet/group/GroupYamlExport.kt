package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.isBase64EchConfigList
import io.nekohasekai.sagernet.fmt.v2ray.usesVlessXhttpEch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean

/** Encode the portable subset. Omit entire nodes when their connection settings cannot be retained. */
internal object GroupYamlExport {
    class Result(val document: String?, val omitted: Int)

    suspend fun fromSource(
        source: String?,
        readLocalNodes: () -> List<AbstractBean>,
        readTemplate: () -> String,
        readConversion: (() -> String)? = null,
        sidebandOverrides: Map<String, Any?> = emptyMap(),
        parseLink: suspend (String) -> AbstractBean?,
    ): Result {
        source?.let { GroupYamlDocument.originalClashYaml(it) }?.let {
            return Result(GroupYamlDocument.overlaySidebands(it, sidebandOverrides), 0)
        }
        val script = readConversion?.let { GroupYamlScript(it()) }
        val links = source?.let(GroupYamlDocument::sourceLinks)
        if (links == null) {
            // Local rows are already the native parser's data model. Avoid a link round trip,
            // which can discard settings the converter needs to report as unsupported.
            return build(readLocalNodes().asSequence(), readTemplate, script, sidebandOverrides)
        }
        val convertedLinks = script?.links(links)?.asSequence()
            ?: links.map { GroupYamlScript.LinkResult.Text(it) }
        var unparsed = 0
        val proxies = buildList {
            for (link in convertedLinks) {
                currentCoroutineContext().ensureActive()
                val converted = when (link) {
                    is GroupYamlScript.LinkResult.Node -> link.fields
                    is GroupYamlScript.LinkResult.Text -> {
                        // The native parser identifies the protocol from the returned URI.
                        val bean = try {
                            parseLink(GroupYamlMarkers.escapeUserInfo(link.text))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IllegalStateException) {
                            null
                        }
                        bean?.let(::convert)
                    }
                    null -> null
                }
                if (converted == null) unparsed++ else add(converted)
            }
        }
        currentCoroutineContext().ensureActive()
        return finish(proxies, unparsed, readTemplate, script, sidebandOverrides)
    }

    fun build(beans: List<AbstractBean>, template: String? = null): Result = build(beans.asSequence(), { template })

    /** Whole-group exports reuse a stored Clash document; subsets are rendered from their rows. */
    fun visibleGroupFromSource(
        source: String?, wholeGroup: Boolean, beans: List<AbstractBean>, template: String,
        sidebands: Map<String, Any?>,
    ): Result {
        if (wholeGroup) {
            source?.let(GroupYamlDocument::originalClashYaml)?.let { original ->
                val root = GroupHosts.loadDocument(original)
                // Stored imported sidebands often mirror the source itself. Avoid re-dumping
                // those fields so comments, key order, and scalar spelling remain byte-for-byte.
                val changed = sidebands.filter { (key, value) -> root[key] != value }
                return Result(GroupYamlDocument.overlaySidebands(original, changed), 0)
            }
        }
        return visibleGroup(beans, template, sidebands)
    }

    // Explicit group exports use only their selected database rows. Conversion scripts
    // and template providers can introduce extra nodes, so they are not node sources here.
    fun visibleGroup(beans: List<AbstractBean>, template: String, sidebands: Map<String, Any?>): Result =
        build(beans.asSequence(), { template }, sidebandOverrides = sidebands, visibleGroupOnly = true)

    private fun build(
        beans: Sequence<AbstractBean>, readTemplate: () -> String?, script: GroupYamlScript? = null,
        sidebandOverrides: Map<String, Any?> = emptyMap(),
        visibleGroupOnly: Boolean = false,
    ): Result {
        var omitted = 0
        val proxies = beans.mapNotNull { bean -> convert(bean).also { if (it == null) omitted++ } }.toList()
        return finish(proxies, omitted, readTemplate, script, sidebandOverrides, visibleGroupOnly)
    }

    internal fun convert(original: AbstractBean): MutableMap<String, Any>? =
        convertLocal(GroupHostMapping.forPublicExport(original))

    internal fun convertLocal(bean: AbstractBean): MutableMap<String, Any>? =
        proxy(bean)?.apply { this["name"] = bean.displayName() }

    private fun finish(
        proxies: List<Map<String, Any?>>, omitted: Int, readTemplate: () -> String?, script: GroupYamlScript?,
        sidebandOverrides: Map<String, Any?>,
        visibleGroupOnly: Boolean = false,
    ): Result {
        val nodes = script?.nodes(proxies) ?: proxies
        val lost = omitted + (proxies.size - nodes.size).coerceAtLeast(0)
        if (nodes.isEmpty()) return Result(null, lost)
        val notice = if (lost == 0) "" else "# Omitted $lost node(s) that could not be converted faithfully.\n"
        return Result(notice + GroupYamlDocument.render(readTemplate(), nodes,
            sidebandOverrides = sidebandOverrides, visibleGroupOnly = visibleGroupOnly), lost)
    }

    private fun proxy(bean: AbstractBean): MutableMap<String, Any>? {
        if (!bean.customConfigJson.isNullOrBlank() || !bean.customOutboundJson.isNullOrBlank()) return null
        val address = bean.serverAddress?.takeIf { it.isNotBlank() } ?: return null
        val out = linkedMapOf<String, Any>("name" to "", "server" to address)
        if (bean !is HysteriaBean) out["port"] = bean.serverPort?.validPort() ?: return null
        when (bean) {
            is ShadowsocksBean -> {
                out["type"] = "ss"
                out["cipher"] = bean.method?.takeIf { it.isNotBlank() } ?: return null
                out["password"] = GroupYamlMarkers.viewTurbo(bean.password).orEmpty()
                out["udp"] = true
                if (bean.sUoT == true) {
                    out["udp-over-tcp"] = true
                    out["udp-over-tcp-version"] = 2
                }
                if (!out.shadowsocksPlugin(bean.plugin)) return null
            }
            is ShadowsocksRBean -> {
                out["type"] = "ssr"
                out["cipher"] = bean.method?.takeIf { it.isNotBlank() } ?: return null
                out["password"] = bean.password.orEmpty()
                out.text("protocol", bean.protocol)
                out.text("protocol-param", bean.protocolParam)
                out.text("obfs", bean.obfs)
                out.text("obfs-param", bean.obfsParam)
                out["udp"] = bean.network() != "tcp"
            }
            is SOCKSBean -> {
                if (bean.protocol != SOCKSBean.PROTOCOL_SOCKS5 || bean.sUoT == true) return null
                out["type"] = "socks5"
                out.text("username", bean.username)
                out.text("password", bean.password)
                out["udp"] = true
            }
            is StandardV2RayBean -> if (!out.standard(bean)) return null
            is HysteriaBean -> if (!out.hysteria(bean)) return null
            is AnyTLSBean -> if (!out.anyTls(bean)) return null
            is TuicBean -> if (!out.tuic(bean)) return null
            is XhttpBean -> if (!out.standaloneXhttp(bean)) return null
            else -> return null
        }
        return out
    }

    private fun MutableMap<String, Any>.shadowsocksPlugin(plugin: String?): Boolean {
        if (plugin.isNullOrBlank() || plugin == "none") return true
        val parts = plugin.split(';')
        if (parts.first() !in setOf("obfs-local", "simple-obfs", "obfs")) return false
        val options = linkedMapOf<String, String>()
        for (part in parts.drop(1).filter { it.isNotBlank() }) {
            val key = when (part.substringBefore('=')) {
                "obfs" -> "mode"
                "obfs-host" -> "host"
                else -> return false
            }
            val value = part.substringAfter('=', "").takeIf { it.isNotBlank() } ?: return false
            if (options.put(key, value) != null) return false
        }
        if (options["mode"] !in setOf("http", "tls")) return false
        this["plugin"] = "obfs"
        this["plugin-opts"] = options
        return true
    }

    private fun MutableMap<String, Any>.standard(bean: StandardV2RayBean): Boolean {
        if (bean.enableMux == true) return false
        val tls = bean.security == "tls"
        if (!tls && !bean.security.isNullOrEmpty() && bean.security != "none") return false
        if (bean.enableECH == true || !bean.echConfig.isNullOrBlank()) {
            if (!tls || !bean.usesVlessXhttpEch() || !bean.realityPubKey.isNullOrBlank()) return false
            val ech = linkedMapOf<String, Any>("enable" to (bean.enableECH == true))
            bean.echConfig?.takeUnless { it.isBlank() }?.let {
                if (!it.isBase64EchConfigList()) return false
                ech["config"] = it
            }
            this["ech-opts"] = ech
        }
        when (bean) {
            is HttpBean -> {
                this["type"] = "http"
                text("username", bean.username)
                text("password", bean.password)
                if (bean.type !in setOf(null, "", "tcp") || (tls &&
                        (!bean.alpn.isNullOrBlank() || !bean.utlsFingerprint.isNullOrBlank() ||
                            !bean.realityPubKey.isNullOrBlank() || bean.enableECH == true))) return false
            }
            is TrojanBean -> {
                if (!tls) return false
                val password = GroupYamlMarkers.fastup(bean.password).orEmpty()
                if (!password.endsWith("#fastup", true) && !bean.mpw.isNullOrBlank()) return false
                this["type"] = "trojan"
                this["password"] = password
                text("mpw", bean.mpw)
                this["udp"] = true
            }
            is VMessBean -> {
                val uuid = GroupYamlMarkers.x365(bean.uuid, explicit = bean.isX365)
                    ?.takeIf { it.isNotBlank() } ?: return false
                val x365 = uuid.endsWith("#x365", true)
                this["uuid"] = uuid
                this["udp"] = true
                if (bean.isVLESS || x365) {
                    this["type"] = "vless"
                    text("flow", bean.encryption?.takeUnless { it == "auto" })
                    text("encryption", bean.vlessEncryption?.takeUnless { it == "none" })
                } else {
                    this["type"] = "vmess"
                    this["cipher"] = bean.encryption?.takeIf { it.isNotBlank() } ?: "auto"
                    this["alterId"] = bean.alterId?.takeIf { it >= 0 } ?: return false
                }
                when (bean.packetEncoding ?: 0) {
                    0 -> when {
                        x365 -> this["packet-encoding"] = "none" // Override the native Clash import's XUDP default.
                        bean.isVLESS -> return false
                    }
                    1 -> this["packet-encoding"] = "packetaddr"
                    2 -> this["packet-encoding"] = "xudp"
                    else -> return false
                }
            }
            else -> return false
        }

        if (tls) {
            // Mihomo's `certificate` is for a client keypair, not a custom trust anchor.
            if (!bean.certificates.isNullOrBlank()) return false
            if (bean !is TrojanBean) this["tls"] = true
            val serverName = bean.sni?.takeIf { it.isNotBlank() } ?: bean.serverAddress
            text(if (bean is VMessBean) "servername" else "sni", serverName)
            if (bean.allowInsecure == true) this["skip-cert-verify"] = true
            strings("alpn", bean.alpn)
            text("client-fingerprint", bean.utlsFingerprint)
            if (!reality(bean.realityPubKey, bean.realityShortId)) return false
        }
        return transport(bean)
    }

    private fun MutableMap<String, Any>.transport(bean: StandardV2RayBean): Boolean {
        val path = bean.path?.takeIf { it.isNotBlank() } ?: "/"
        when (bean.type) {
            null, "", "tcp" -> Unit
            "ws", "httpupgrade" -> {
                this["network"] = "ws"
                val upgrade = bean.type == "httpupgrade"
                val opts = linkedMapOf<String, Any>("path" to if (upgrade) path else path.substringBefore("?ed="))
                bean.host?.takeIf { it.isNotBlank() }?.let { opts["headers"] = mapOf("Host" to it) }
                if (upgrade) {
                    opts["v2ray-http-upgrade"] = true
                } else {
                    val legacyEarlyData = path.contains("?ed=")
                    val size = bean.wsMaxEarlyData?.takeIf { it > 0 }
                        ?: if (legacyEarlyData) (path.substringAfter("?ed=").toIntOrNull() ?: 2048) else 0
                    if (size > 0) {
                        opts["max-early-data"] = size
                        opts.text("early-data-header-name", bean.earlyDataHeaderName?.takeIf { it.isNotBlank() }
                            ?: if (legacyEarlyData) "Sec-WebSocket-Protocol" else null)
                    }
                }
                this["ws-opts"] = opts
            }
            "grpc" -> {
                this["network"] = "grpc"
                this["grpc-opts"] = mapOf("grpc-service-name" to bean.path.orEmpty())
            }
            "xhttp", "splithttp" -> {
                val x365 = (this["uuid"] as? String)?.endsWith("#x365", true) == true
                if (bean !is VMessBean || this["type"] != "vless" || (!x365 &&
                        (!bean.xhttpExtra.isNullOrBlank() ||
                            !bean.vlessEncryption.isNullOrBlank() && bean.vlessEncryption != "none"))) return false
                this["network"] = "xhttp"
                this["xhttp-opts"] = linkedMapOf<String, Any>("path" to path, "mode" to (bean.xhttpMode?.takeIf { it.isNotBlank() } ?: "auto"))
                    .apply {
                        text("host", bean.host)
                        if (x365) text("extra", bean.xhttpExtra)
                    }
            }
            else -> return false
        }
        return true
    }

    private fun MutableMap<String, Any>.standaloneXhttp(bean: XhttpBean): Boolean {
        this["type"] = "xhttp"
        text("password", bean.password)
        text("sess", bean.sess)
        text("auth", bean.auth)
        text("uuid", bean.uuid)
        text("padding-len", bean.paddingLen)
        // A Clash node without a gateway historically uses server/port as both endpoints.
        // An explicit empty landing endpoint keeps a native gateway-only node gateway-only.
        val landing = bean.landingServer.orEmpty()
        val landingPort = bean.landingPort ?: 0
        if (landing.isNotBlank() && landingPort.validPort() != null) {
            this["gateway-server"] = getValue("server")
            this["gateway-port"] = getValue("port")
            this["server"] = landing
            this["port"] = landingPort
        } else {
            this["landing-server"] = landing
            this["landing-port"] = landingPort
        }
        text("outbound-extra", bean.outboundExtraJson)
        return true
    }

    private fun MutableMap<String, Any>.hysteria(bean: HysteriaBean): Boolean {
        if (!bean.caText.isNullOrBlank() || bean.protocol != HysteriaBean.PROTOCOL_UDP) return false
        val ports = bean.serverPorts?.split(',')?.map { raw ->
            val range = raw.trim().replace(':', '-').split('-')
            val first = range.firstOrNull()?.trim()?.toIntOrNull()?.validPort() ?: return false
            when (range.size) {
                1 -> first.toString()
                2 -> {
                    val last = range.last().trim().toIntOrNull()?.validPort()?.takeIf { it >= first } ?: return false
                    "$first-$last"
                }
                else -> return false
            }
        } ?: return false
        val single = ports.singleOrNull()?.toIntOrNull()
        if (single != null) this["port"] = single else this["ports"] = ports.joinToString(",")
        text("sni", bean.sni)
        if (bean.allowInsecure == true) this["skip-cert-verify"] = true
        bean.uploadMbps?.takeIf { it > 0 }?.let { this["up"] = "$it Mbps" }
        bean.downloadMbps?.takeIf { it > 0 }?.let { this["down"] = "$it Mbps" }
        val interval = bean.hopInterval?.takeIf { it > 0 }
        when (bean.protocolVersion) {
            1 -> {
                if ("up" !in this || "down" !in this) return false
                this["type"] = "hysteria"
                strings("alpn", bean.alpn)
                when (bean.authPayloadType) {
                    HysteriaBean.TYPE_BASE64 -> text("auth", bean.authPayload)
                    HysteriaBean.TYPE_STRING -> text("auth-str", bean.authPayload)
                    HysteriaBean.TYPE_NONE -> Unit
                    else -> return false
                }
                text("obfs", bean.obfuscation)
                bean.streamReceiveWindow?.takeIf { it > 0 }?.let { this["recv-window-conn"] = it }
                bean.connectionReceiveWindow?.takeIf { it > 0 }?.let { this["recv-window"] = it }
                if (bean.disableMtuDiscovery == true) this["disable-mtu-discovery"] = true
                if (interval != null) this["hop-interval"] = interval
            }
            2 -> {
                this["type"] = "hysteria2"
                this["alpn"] = listOf("h3")
                text("password", bean.authPayload)
                bean.obfuscation?.takeIf { it.isNotBlank() }?.let {
                    this["obfs"] = "salamander"
                    this["obfs-password"] = it
                }
                // Mihomo parses this option as an unsigned range of seconds, without a unit suffix.
                if (single == null && interval != null) {
                    if (interval < 5) return false // Mihomo clamps shorter values.
                    this["hop-interval"] = interval.toString()
                }
            }
            else -> return false
        }
        return true
    }

    private fun MutableMap<String, Any>.anyTls(bean: AnyTLSBean): Boolean {
        if (!bean.certificates.isNullOrBlank() || !bean.certificateSha256.isNullOrBlank() ||
            !bean.echConfig.isNullOrBlank() || !bean.realityPubKey.isNullOrBlank() ||
            !bean.realityShortId.isNullOrBlank()) return false
        this["type"] = "anytls"
        this["password"] = bean.password.orEmpty()
        this["udp"] = true
        text("sni", bean.sni)
        strings("alpn", bean.alpn)
        if (bean.allowInsecure == true) this["skip-cert-verify"] = true
        this["client-fingerprint"] = bean.utlsFingerprint?.trim()?.takeIf { it.isNotBlank() } ?: "chrome"
        return true
    }

    private fun MutableMap<String, Any>.tuic(bean: TuicBean): Boolean {
        if (bean.protocolVersion != 5 || !bean.caText.isNullOrBlank() || !bean.customJSON.isNullOrBlank()) return false
        this["type"] = "tuic"
        this["uuid"] = bean.uuid?.takeIf { it.isNotBlank() } ?: return false
        this["password"] = bean.token.orEmpty()
        text("sni", bean.sni)
        strings("alpn", bean.alpn)
        if (bean.allowInsecure == true) this["skip-cert-verify"] = true
        if (bean.disableSNI == true) this["disable-sni"] = true
        if (bean.reduceRTT == true) this["reduce-rtt"] = true
        text("congestion-controller", bean.congestionController)
        text("udp-relay-mode", bean.udpRelayMode)
        return true
    }

    private fun MutableMap<String, Any>.reality(publicKey: String?, shortId: String?): Boolean {
        if (publicKey.isNullOrBlank()) return shortId.isNullOrBlank()
        this["reality-opts"] = linkedMapOf<String, Any>("public-key" to publicKey).apply { text("short-id", shortId) }
        if ("client-fingerprint" !in this) this["client-fingerprint"] = "chrome"
        return true
    }

    private fun MutableMap<String, Any>.text(key: String, value: String?) {
        if (!value.isNullOrEmpty()) this[key] = value
    }

    private fun MutableMap<String, Any>.strings(key: String, value: String?) {
        val items = value.orEmpty().split(',', '\n', '\r').map(String::trim).filter(String::isNotEmpty)
        if (items.isNotEmpty()) this[key] = items
    }

    private fun Int.validPort(): Int? = takeIf { it in 1..65535 }
}
