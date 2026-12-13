package io.nekohasekai.sagernet.group

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.masque.MASQUEBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.juicity.JuicityBean
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import moe.matsuri.nb4a.proxy.snell.SnellBean

internal sealed interface CredentialTarget {
    object Blocked : CredentialTarget
    object NotApplicable : CredentialTarget
    class Writable(val write: (String) -> Unit) : CredentialTarget
}

/** Never infer a credential from a display name,
 * ProxyEntity.uuid (record identity), a nested transport type, or arbitrary JSON keys. */
internal fun credentialTarget(bean: AbstractBean): CredentialTarget {
    // Merged options can override the native type or credential at runtime.
    if (!bean.customConfigJson.isNullOrBlank() &&
        jsonObject(bean.customConfigJson)?.has("outbounds") != false) return CredentialTarget.Blocked
    if (!bean.customOutboundJson.isNullOrBlank()) {
        val merge = jsonObject(bean.customOutboundJson) ?: return CredentialTarget.Blocked
        if (listOf("type", "uuid", "password", "psk", "auth", "auth_str").any(merge::has)) return CredentialTarget.Blocked
    }
    return when (bean) {
        is WireGuardBean, is MASQUEBean, is ChainBean -> CredentialTarget.NotApplicable
        is VMessBean -> CredentialTarget.Writable { value -> bean.uuid = if (bean.isVLESS) CredentialSuffix.VLESS.replace(bean.uuid, value) else value }
        is TrojanBean -> CredentialTarget.Writable { value -> bean.password = CredentialSuffix.TROJAN.replace(bean.password, value) }
        is ShadowsocksBean -> CredentialTarget.Writable { value -> bean.password = CredentialSuffix.SS.replace(bean.password, value) }
        is AnyTLSBean -> CredentialTarget.Writable { value -> bean.password = CredentialSuffix.ANYTLS.replace(bean.password, value) }
        is SOCKSBean -> CredentialTarget.Writable { value -> bean.password = value }
        is HttpBean -> CredentialTarget.Writable { value -> bean.password = value }
        is ShadowsocksRBean -> CredentialTarget.Writable { value -> bean.password = value }
        is TrojanGoBean -> CredentialTarget.Writable { value -> bean.password = value }
        is MieruBean -> CredentialTarget.Writable { value -> bean.password = value }
        is NaiveBean -> CredentialTarget.Writable { value -> bean.password = value }
        is ShadowTLSBean -> if (bean.version == 1) CredentialTarget.NotApplicable else CredentialTarget.Writable { value -> bean.password = value }
        is SSHBean -> if (bean.authType != SSHBean.AUTH_TYPE_PASSWORD) CredentialTarget.NotApplicable else CredentialTarget.Writable { value -> bean.password = value }
        is HysteriaBean -> if (bean.protocolVersion == 2 || bean.authPayloadType == HysteriaBean.TYPE_STRING)
            CredentialTarget.Writable { value -> bean.authPayload = value } else CredentialTarget.NotApplicable
        // Both have a separate login UUID; keep it, change only the password.
        is TuicBean -> if (bean.protocolVersion == 4) CredentialTarget.NotApplicable else CredentialTarget.Writable { value -> bean.token = value }
        is JuicityBean -> CredentialTarget.Writable { value -> bean.password = value }
        is SnellBean -> CredentialTarget.Writable { value -> bean.psk = value }
        is ConfigBean -> rawCredentialTarget(bean)
        else -> CredentialTarget.Blocked // Native Heysocks XhttpBean and opaque extension beans.
    }
}

private fun jsonObject(text: String?): JsonObject? = try {
    JsonParser.parseString(text) as? JsonObject
} catch (_: RuntimeException) { null }

private fun rawCredentialTarget(bean: ConfigBean): CredentialTarget {
    if (bean.type != 1) return CredentialTarget.Blocked // Full configs have no single node credential.
    val out = jsonObject(bean.config) ?: return CredentialTarget.Blocked
    val protocol = out["type"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    val field = when (protocol) {
        "direct", "block", "wireguard", "masque", "selector", "urltest" -> return CredentialTarget.NotApplicable
        "vmess", "vless" -> "uuid"
        "oppa", "trojan", "shadowsocks", "anytls", "hysteria2", "http", "socks", "juicity", "tuic" -> "password"
        else -> return CredentialTarget.Blocked // In particular Ninja and raw/legacy private XHTTP.
    }
    val old = out[field]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return CredentialTarget.Blocked
    val suffix = when (protocol) {
        "vless" -> CredentialSuffix.VLESS
        "trojan" -> CredentialSuffix.TROJAN
        "shadowsocks" -> CredentialSuffix.SS
        "anytls" -> CredentialSuffix.ANYTLS
        else -> null
    }
    return CredentialTarget.Writable { value ->
        out.addProperty(field, suffix?.replace(old, value) ?: value)
        bean.config = out.toString()
    }
}
