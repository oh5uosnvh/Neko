package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException

/** Inspect final JSON, including raw profiles and both levels of custom JSON merge. */
internal fun String.tunnelInboundCount(): Int? {
    val root = try {
        JsonParser.parseString(this)
    } catch (_: JsonSyntaxException) {
        return null // Retain the native decoder's error for malformed JSON.
    }
    if (!root.isJsonObject) return null
    val inbounds = root.asJsonObject["inbounds"] ?: return 0
    if (inbounds.isJsonNull) return 0
    if (!inbounds.isJsonArray) return null
    return inbounds.asJsonArray.count { inbound ->
        inbound.isJsonObject && inbound.asJsonObject["type"]?.let {
            it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString == "tun"
        } == true
    }
}
