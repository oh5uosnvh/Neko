package moe.matsuri.nb4a.proxy.config

import com.google.gson.JsonObject
import io.nekohasekai.sagernet.fmt.AbstractBean
import moe.matsuri.nb4a.proxy.xhttp.toNativeXhttpOrNull
import com.google.gson.JsonParser

/** Recognize typed sing-box JSON before loose legacy format heuristics such as `method`. */
object RawOutboundJson {
    fun parse(text: String, forSubscription: Boolean, checkpoint: () -> Unit = {}): List<AbstractBean>? {
        val root = io.nekohasekai.sagernet.ktx.checkingReader(text, checkpoint).use(JsonParser::parseReader)
        checkpoint()
        if (root.isJsonArray) {
            val parsed = root.asJsonArray.map { parse(it.toString(), forSubscription, checkpoint) }
            if (parsed.all { it != null }) return parsed.flatMap { it!! }
            return null // legacy mixed arrays still use RawUpdater's strict per-entry parser
        }
        if (!root.isJsonObject) return null
        val json = root.asJsonObject
        fun bean(value: JsonObject, complete: Boolean = false) = ConfigBean().apply {
            type = if (complete) 0 else 1
            config = value.toString()
            name = value.get("tag")?.takeIf { it.isJsonPrimitive }?.asString
            initializeDefaultValues()
        }.let { it.toNativeXhttpOrNull() ?: it }
        val outbounds = json.get("outbounds")?.takeIf { it.isJsonArray }?.asJsonArray
        if (outbounds != null) {
            // Manual reimport of a complete exported graph must not split away DNS/detour targets.
            // Subscription extraction intentionally retains the existing per-node semantics.
            val hasReferences = outbounds.any { entry ->
                entry.isJsonObject && listOf("detour", "domain_resolver", "outbounds").any { entry.asJsonObject.has(it) }
            } || json.get("route")?.takeIf { it.isJsonObject }?.asJsonObject?.has("default_domain_resolver") == true
            if (!forSubscription && hasReferences) {
                return listOf(bean(json, complete = true))
            }
            val builtins = setOf("dns", "block", "direct", "selector", "urltest")
            return outbounds.mapNotNull { entry ->
                checkpoint()
                require(entry.isJsonObject) { "Malformed sing-box outbound entry" }
                val obj = entry.asJsonObject
                val type = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString
                require(!type.isNullOrBlank()) { "Missing sing-box outbound type" }
                if (type in builtins) null else bean(obj)
            }
        }
        if (json.has("type") && json.has("server") && json.has("server_port")) return listOf(bean(json))
        return null
    }
}
