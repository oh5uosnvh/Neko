package moe.matsuri.nb4a.proxy.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Old names are import aliases only. Never rewrite unrelated nested transport types. */
object ProtocolAliases {
    fun normalizeJson(text: String): String = runCatching {
        val root = JsonParser.parseString(text)
        var changed = false
        fun outbound(node: JsonObject) {
            val type = node["type"]?.takeIf { it.isJsonPrimitive }?.asString ?: return
            val field: String
            val marker: String
            when (type) {
                "x365" -> { node.addProperty("type", "vless"); field = "uuid"; marker = "#x365" }
                "fastup" -> { node.addProperty("type", "trojan"); field = "password"; marker = "#fastup" }
                else -> return
            }
            val credential = node[field]?.asString.orEmpty()
            if (!credential.endsWith(marker, true)) node.addProperty(field, credential + marker)
            changed = true
        }
        if (root.isJsonObject) {
            val obj = root.asJsonObject
            if (obj.has("outbounds")) {
                obj["outbounds"].asJsonArray.forEach { if (it.isJsonObject) outbound(it.asJsonObject) }
            } else outbound(obj)
        }
        if (changed) root.toString() else text
    }.getOrDefault(text)
}
