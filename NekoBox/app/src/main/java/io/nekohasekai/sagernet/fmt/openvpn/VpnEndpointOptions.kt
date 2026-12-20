package io.nekohasekai.sagernet.fmt.openvpn

import com.google.common.net.InetAddresses
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import java.net.IDN

internal fun vpnHost(value: String?): String {
    val host = value.orEmpty().trim().removeSurrounding("[", "]")
    require(host.isNotEmpty()) { "Server host is required." }
    if (InetAddresses.isInetAddress(host)) return host
    val ascii = runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) }.getOrDefault("")
    require(ascii.isNotEmpty() && ascii.length <= 254 && ascii != "." &&
        !ascii.all { it.isDigit() || it == '.' }) {
        "Enter a server hostname or IP address without a scheme, port, or path."
    }
    return ascii
}

internal fun vpnPort(port: Int?): Int = requireNotNull(port?.takeIf { it in 1..65535 }) {
    "Server port must be between 1 and 65535."
}

internal fun vpnMtu(mtu: Int?, default: Int, max: Int = 65535): Int =
    requireNotNull((mtu ?: default).takeIf { it in 576..max }) { "MTU must be between 576 and $max." }

internal fun vpnList(text: String?): List<String> = text.orEmpty().split(',', '\n')
    .map(String::trim).filter(String::isNotEmpty)

internal fun MutableMap<String, Any>.vpnText(key: String, value: String?, trim: Boolean = true) {
    val text = if (trim) value.orEmpty().trim() else value.orEmpty()
    if (text.isNotEmpty()) put(key, text)
}

internal fun vpnExclusive(inline: String?, options: Map<String, Any>, pathKey: String, label: String): Boolean {
    val hasInline = !inline.isNullOrBlank()
    val hasPath = pathKey in options
    require(!hasInline || !hasPath) { "Use either inline $label or its advanced JSON path, not both." }
    return hasInline || hasPath
}

// A deliberately bounded subset of v1.14.10; no replacement/patch semantics or untyped objects.
internal class VpnJsonRule(val read: (JsonReader, String) -> Any)

internal fun vpnAdvanced(raw: String?, schema: Map<String, VpnJsonRule>): MutableMap<String, Any> {
    if (raw.isNullOrBlank()) return mutableMapOf()
    try {
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            val result = readVpnObject(reader, "Advanced JSON", schema)
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Advanced JSON must contain one object." }
            return result
        }
    } catch (_: IOException) {
        throw IllegalArgumentException("Advanced JSON must be a valid JSON object.")
    } catch (_: IllegalStateException) {
        throw IllegalArgumentException("Advanced JSON must be a valid JSON object.")
    }
}

private fun readVpnObject(reader: JsonReader, path: String, schema: Map<String, VpnJsonRule>): MutableMap<String, Any> {
    require(reader.peek() == JsonToken.BEGIN_OBJECT) { "$path must be a JSON object." }
    val result = mutableMapOf<String, Any>()
    reader.beginObject()
    while (reader.hasNext()) {
        // Report only known paths so accidentally pasted credentials are not echoed in errors.
        val key = reader.nextName()
        val rule = requireNotNull(schema[key]) { "$path contains an unsupported or editor-managed option." }
        require(key !in result) { "$path.$key is duplicated." }
        result[key] = rule.read(reader, "$path.$key")
    }
    reader.endObject()
    return result
}

internal fun vpnObject(schema: Map<String, VpnJsonRule>) = VpnJsonRule { reader, path ->
    readVpnObject(reader, path, schema)
}

internal fun vpnArray(item: VpnJsonRule) = VpnJsonRule { reader, path ->
    require(reader.peek() == JsonToken.BEGIN_ARRAY) { "$path must be an array." }
    reader.beginArray()
    val values = buildList {
        while (reader.hasNext()) add(item.read(reader, "$path[$size]"))
    }
    reader.endArray()
    require(values.isNotEmpty()) { "$path must not be empty." }
    values
}

internal fun vpnString(allowEmpty: Boolean = false, valid: (String) -> Boolean = { true }) = VpnJsonRule { reader, path ->
    require(reader.peek() == JsonToken.STRING) { "$path must be a string." }
    reader.nextString().also {
        require((allowEmpty || it.isNotBlank()) && valid(it)) { "$path has an invalid value." }
    }
}

internal fun vpnEnum(vararg choices: String) = vpnString { it in choices }

internal val vpnBoolean = VpnJsonRule { reader, path ->
    require(reader.peek() == JsonToken.BOOLEAN) { "$path must be a boolean." }
    reader.nextBoolean()
}

internal fun vpnUInt(max: Long = 4294967295L) = VpnJsonRule { reader, path ->
    require(reader.peek() == JsonToken.NUMBER) { "$path must be an unsigned integer." }
    val value = reader.nextString()
    require(value.all { it in '0'..'9' }) { "$path must be an unsigned integer." }
    requireNotNull(value.toLongOrNull()?.takeIf { it in 0..max }) { "$path is out of range." }
}

private val durationPattern = Regex("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:ns|[uµμ]s|ms|s|m|h)")
internal val vpnDuration = vpnString { value ->
    value == "0" || durationPattern.findAll(value).joinToString("") { it.value } == value
}

internal fun vpnPath() = vpnString { it.startsWith('/') && it.none(Char::isISOControl) }

@Suppress("UNCHECKED_CAST") // Only called for sub-objects produced by vpnObject.
internal fun MutableMap<String, Any>.vpnSubOptions(key: String): MutableMap<String, Any> =
    (remove(key) as? MutableMap<String, Any>) ?: mutableMapOf()
