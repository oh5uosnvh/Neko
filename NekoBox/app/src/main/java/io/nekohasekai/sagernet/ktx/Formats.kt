package io.nekohasekai.sagernet.ktx

import kotlinx.coroutines.ensureActive

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.Serializable
import io.nekohasekai.sagernet.fmt.http.parseHttp
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria1
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria2
import io.nekohasekai.sagernet.fmt.naive.parseNaive
import io.nekohasekai.sagernet.fmt.parseUniversal
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.shadowsocksr.parseShadowsocksR
import io.nekohasekai.sagernet.fmt.socks.parseSOCKS
import io.nekohasekai.sagernet.fmt.trojan.parseTrojan
import io.nekohasekai.sagernet.fmt.tuic.parseTuic
import io.nekohasekai.sagernet.fmt.juicity.parseJuicity
import io.nekohasekai.sagernet.fmt.masque.parseMasque
import io.nekohasekai.sagernet.fmt.mieru.parseMieru
import io.nekohasekai.sagernet.fmt.trojan_go.parseTrojanGo
import io.nekohasekai.sagernet.fmt.v2ray.parseV2Ray
import moe.matsuri.nb4a.proxy.anytls.parseAnytls
import moe.matsuri.nb4a.utils.JavaUtil.gson
import moe.matsuri.nb4a.utils.Util
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import io.nekohasekai.sagernet.group.SubscriptionNames
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// JSON & Base64

fun JSONObject.toStringPretty(): String {
    return gson.toJson(JsonParser.parseString(this.toString()))
}

inline fun <reified T : Any> JSONArray.filterIsInstance(): List<T> {
    val list = mutableListOf<T>()
    for (i in 0 until this.length()) {
        if (this[i] is T) list.add(this[i] as T)
    }
    return list
}

inline fun JSONArray.forEach(action: (Int, Any) -> Unit) {
    for (i in 0 until this.length()) {
        action(i, this[i])
    }
}

inline fun JSONObject.forEach(action: (String, Any) -> Unit) {
    for (k in this.keys()) {
        action(k, this.get(k))
    }
}

fun isJsonObjectValid(j: Any): Boolean {
    if (j is JSONObject) return true
    if (j is JSONArray) return true
    try {
        JSONObject(j as String)
    } catch (ex: JSONException) {
        try {
            JSONArray(j)
        } catch (ex1: JSONException) {
            return false
        }
    }
    return true
}

// wtf hutool
fun JSONObject.getStr(name: String): String? {
    val obj = this.opt(name) ?: return null
    if (obj is String) {
        if (obj.isBlank()) {
            return null
        }
        return obj
    } else {
        return null
    }
}

fun JSONObject.getBool(name: String): Boolean? {
    return try {
        getBoolean(name)
    } catch (ignored: Exception) {
        null
    }
}


// 重名了喵
fun JSONObject.getIntNya(name: String): Int? {
    return try {
        getInt(name)
    } catch (ignored: Exception) {
        null
    }
}


fun String.decodeBase64UrlSafe(): String {
    return String(Util.b64Decode(this))
}

fun String.redactLink(): String {
    val trimmed = trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return "<redacted>"
    val scheme = trimmed.substring(0, schemeEnd)
    val authority = trimmed.substring(schemeEnd + 3)
        .substringBefore('#')
        .substringBefore('?')
        .substringBefore('/')
    val atIndex = authority.lastIndexOf('@')
    return if (atIndex >= 0 && atIndex + 1 < authority.length) {
        "$scheme://<redacted>@${authority.substring(atIndex + 1)}"
    } else {
        "$scheme://<redacted>"
    }
}

// Sub

class SubscriptionFoundException(val link: String) : RuntimeException()

suspend fun parseProxies(text: String, forSubscription: Boolean = false): List<AbstractBean> =
    parseProxies(text, forSubscription, forConfigEditor = false)

/** Validate each link independently so a malformed edit cannot silently remove a node. */
internal suspend fun parseConfigNodeLinks(text: String): List<AbstractBean> = buildList {
    for ((index, rawLine) in text.lineSequence().withIndex()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith('#')) continue
        // A single URI may use an unescaped space in its display-name fragment.
        val links = line.split(Regex("\\s+(?=[a-zA-Z][a-zA-Z0-9+.-]*://)"))
        for (link in links) {
            val node = parseProxies(link, forSubscription = true, forConfigEditor = true).singleOrNull()
            checkNotNull(node) { "Invalid node link on line ${index + 1}" }
            add(node)
        }
    }
}

private suspend fun parseProxies(
    text: String, forSubscription: Boolean, forConfigEditor: Boolean,
): List<AbstractBean> {
    val parseContext = kotlinx.coroutines.currentCoroutineContext()
    val lines = text.lineSequence().map { line ->
        parseContext.ensureActive()
        line.trim()
    }.filter { it.isNotEmpty() }
    val links = lines.flatMap { it.splitToSequence(' ') }.filter { it.isNotEmpty() }
    val linksByLine = lines

    val entities = ArrayList<AbstractBean>()
    val entitiesByLine = ArrayList<AbstractBean>()
    var pendingSubscriptionLink: String? = null

    fun String.hasExplicitProxyPortOrCredentials(): Boolean {
        val parsed = runCatching { java.net.URI(this) }.getOrNull() ?: return false
        return parsed.port in 1..65535 || !parsed.rawUserInfo.isNullOrBlank()
    }

    fun logParseFailure(error: Throwable) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        if (!forConfigEditor) Logs.w(error)
    }

    fun String.parseLink(entities: ArrayList<AbstractBean>, allowHttpSubscription: Boolean) {
        if (!forSubscription && (startsWith("clash://install-config?", ignoreCase = true) ||
                startsWith("sn://subscription?", ignoreCase = true))) {
            throw SubscriptionFoundException(this)
        }

        val lower = lowercase()
        if (lower.startsWith("sn://")) {
            Logs.d("Try parse universal link")
            runCatching {
                entities.add(parseUniversal(this, strict = forConfigEditor))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("socks://") || lower.startsWith("socks4://") || lower.startsWith("socks4a://") || lower.startsWith(
                "socks5://"
            )
        ) {
            Logs.d("Try parse socks link")
            runCatching {
                entities.add(parseSOCKS(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("http://") || lower.startsWith("https://")) {
            // In subscription payloads, never treat a bare webpage URL (e.g. https://example.com
            // inside an HTTP 200 maintenance page) as an HTTP proxy node unless it declares an
            // explicit proxy port or credentials.
            val url = toHttpUrlOrNull() ?: return
            if (forSubscription && !hasExplicitProxyPortOrCredentials() &&
                (!forConfigEditor || SubscriptionNames.isSubscriptionUrl(url))
            ) return
            if (!forSubscription && SubscriptionNames.isSubscriptionUrl(url)) {
                if (allowHttpSubscription && pendingSubscriptionLink == null) {
                    pendingSubscriptionLink = HttpUrl.Builder()
                        .scheme("https")
                        .host("install-config")
                        .addQueryParameter("url", this)
                        .build()
                        .toString()
                        .replaceFirst("https://", "clash://")
                }
                return
            }
            Logs.d("Try parse http link")
            runCatching {
                entities.add(parseHttp(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("vmess://")) {
            Logs.d("Try parse v2ray link")
            runCatching {
                entities.add(parseV2Ray(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("vless://") || lower.startsWith("x365://")) {
            Logs.d("Try parse vless link")
            runCatching {
                entities.add(parseV2Ray(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("trojan://") || lower.startsWith("fastup://")) {
            Logs.d("Try parse trojan link")
            runCatching {
                entities.add(parseTrojan(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("trojan-go://")) {
            Logs.d("Try parse trojan-go link")
            runCatching {
                entities.add(parseTrojanGo(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("ssr://")) {
            runCatching { parseShadowsocksR(this) }.onSuccess { entities.add(it) }.onFailure {
                if (forSubscription && !forConfigEditor) throw it
                Logs.w("Invalid ShadowsocksR link")
            }
        } else if (lower.startsWith("ss://")) {
            Logs.d("Try parse shadowsocks link")
            runCatching {
                entities.add(parseShadowsocks(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("naive+")) {
            Logs.d("Try parse naive link")
            runCatching {
                entities.add(parseNaive(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("hysteria://")) {
            Logs.d("Try parse hysteria1 link")
            runCatching {
                entities.add(parseHysteria1(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("hysteria2://") || lower.startsWith("hy2://")) {
            Logs.d("Try parse hysteria2 link")
            runCatching {
                entities.add(parseHysteria2(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("tuic://")) {
            Logs.d("Try parse TUIC link")
            runCatching {
                entities.add(parseTuic(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("masque://")) {
            Logs.d("Try parse MASQUE link")
            runCatching {
                entities.add(parseMasque(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("juicity://")) {
            Logs.d("Try parse Juicity link")
            runCatching {
                entities.add(parseJuicity(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("anytls://")) {
            Logs.d("Try parse anytls link")
            runCatching {
                entities.add(parseAnytls(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("snell://")) {
            Logs.d("Try parse snell link")
            runCatching {
                entities.add(moe.matsuri.nb4a.proxy.snell.parseSnell(this))
            }.onFailure {
                logParseFailure(it)
            }
        } else if (lower.startsWith("xhttp://") || lower.startsWith("heysocks://")) {
            entities.add(moe.matsuri.nb4a.proxy.config.HeysocksImport.parseLink(this))
        } else if (lower.startsWith("oppa://")) {
            entities.add(moe.matsuri.nb4a.proxy.config.PrivateOutboundImport.parseOppaNode(this))
        } else if (lower.startsWith("mieru://")) {
            Logs.d("Try parse mieru link")
            runCatching {
                entities.add(parseMieru(this))
            }.onFailure {
                logParseFailure(it)
            }
        }
    }

    if (forConfigEditor) {
        try {
            text.parseLink(entities, allowHttpSubscription = false)
            return entities.onEach { it.initializeDefaultValues() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        }
    }
    for (link in links) {
        parseContext.ensureActive()
        link.parseLink(entities, allowHttpSubscription = false)
    }
    for (link in linksByLine) {
        parseContext.ensureActive()
        link.parseLink(entitiesByLine, allowHttpSubscription = true)
    }
    if (entities.onEach { it.initializeDefaultValues() }.size == entitiesByLine.onEach { it.initializeDefaultValues() }.size) run test@{
        entities.forEachIndexed { index, bean ->
            val lineBean = entitiesByLine[index]
            if (bean == lineBean && bean.displayName() != lineBean.displayName()) {
                return@test
            }
        }
    }
    val result = if (entities.size > entitiesByLine.size) entities else entitiesByLine
    if (!forSubscription && result.isEmpty() && pendingSubscriptionLink != null) {
        throw SubscriptionFoundException(pendingSubscriptionLink!!)
    }
    return result
}

fun <T : Serializable> T.applyDefaultValues(): T {
    initializeDefaultValues()
    return this
}
