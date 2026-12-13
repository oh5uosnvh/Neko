package io.nekohasekai.sagernet.group

import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/** A new JS realm for each phase. Only bounded JSON values cross the JNI boundary. */
internal class GroupYamlScript(source: String) {
    sealed interface LinkResult {
        data class Text(val text: String) : LinkResult
        data class Node(val fields: Map<String, Any?>) : LinkResult
    }

    private val script = source.removePrefix("\uFEFF").let {
        requireConversion(it.length <= SCRIPT_LIMIT)
        it.toByteArray(Charsets.UTF_8).also { bytes -> requireConversion(bytes.size <= SCRIPT_LIMIT) }
    }

    fun links(input: Sequence<String>): List<LinkResult?> = guarded {
        val links = buildList {
            var chars = 0
            for (text in input) {
                requireConversion(size < ITEM_LIMIT && text.length <= JSON_LIMIT - chars)
                chars += text.length
                add(mapOf("text" to text, "scheme" to GroupYamlDocument.linkScheme(text)))
            }
        }
        val output = evaluate("links", links)
        requireConversion(output.size == links.size)
        output.map { item ->
            if (item == null) return@map null
            val fields = jsonObject(item)
            when {
                fields.containsKey("node") && !fields.containsKey("text") -> LinkResult.Node(jsonObject(fields["node"]))
                !fields.containsKey("node") -> LinkResult.Text(fields["text"] as? String ?: failConversion())
                else -> failConversion()
            }
        }
    }

    fun nodes(input: List<Map<String, Any?>>): List<MutableMap<String, Any?>> = guarded {
        evaluate("nodes", input).map { raw ->
            jsonObject(raw).also { node ->
                for (field in listOf("name", "type", "server")) {
                    requireConversion((node[field] as? String)?.isNotBlank() == true)
                }
                val port = node["port"]
                val type = node["type"]
                requireConversion((port is Number && port.toDouble() in 1.0..65535.0 &&
                    port.toDouble() == port.toInt().toDouble()) ||
                    (port == null && (type == "hysteria" || type == "hysteria2") &&
                        (node["ports"] as? String)?.isNotBlank() == true))
            }
        }
    }

    private fun evaluate(phase: String, records: List<Map<String, Any?>>): List<*> {
        requireConversion(records.size <= ITEM_LIMIT)
        val sink = BoundedJson()
        gson.toJson(mapOf("phase" to phase, phase to records), sink)
        val input = sink.toString().toByteArray(Charsets.UTF_8)
        requireConversion(input.size <= JSON_LIMIT)
        val output = synchronized(nativeLock) { GroupYamlScriptNative.evaluate(script, input) } ?: failConversion()
        requireConversion(output.size <= JSON_LIMIT)
        val reader = JsonReader(StringReader(output.decodeToString(throwOnInvalidSequence = true)))
        reader.strictness = Strictness.STRICT
        val root = jsonObject(readValue(reader, 0))
        requireConversion(reader.peek() == JsonToken.END_DOCUMENT)
        return (root[phase] as? List<*>)?.takeIf { it.size <= ITEM_LIMIT } ?: failConversion()
    }

    private fun readValue(reader: JsonReader, depth: Int): Any? {
        requireConversion(depth <= 32)
        return when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> buildList {
                reader.beginArray()
                while (reader.hasNext()) {
                    requireConversion(size < ITEM_LIMIT)
                    add(readValue(reader, depth + 1))
                }
                reader.endArray()
            }
            JsonToken.BEGIN_OBJECT -> linkedMapOf<String, Any?>().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    requireConversion(size < ITEM_LIMIT)
                    put(reader.nextName(), readValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { number ->
                number.toIntOrNull() ?: number.toLongOrNull() ?: number.toDouble().also {
                    requireConversion(it.isFinite())
                }
            }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); null }
            else -> failConversion()
        }
    }

    @Suppress("UNCHECKED_CAST") // readValue constructs only string-keyed maps.
    private fun jsonObject(value: Any?): MutableMap<String, Any?> =
        value as? MutableMap<String, Any?> ?: failConversion()

    private class BoundedJson : Appendable {
        private val buffer = StringBuilder()
        override fun append(value: Char): Appendable = apply {
            requireConversion(buffer.length < JSON_LIMIT)
            buffer.append(value)
        }

        override fun append(value: CharSequence?): Appendable = append(value, 0, (value ?: "null").length)

        override fun append(value: CharSequence?, start: Int, end: Int): Appendable = apply {
            requireConversion(end - start <= JSON_LIMIT - buffer.length)
            buffer.append(value, start, end)
        }

        override fun toString(): String = buffer.toString()
    }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (_: Exception) {
        failConversion()
    } catch (_: LinkageError) {
        failConversion()
    }

    private companion object {
        const val SCRIPT_LIMIT = 256 * 1024
        const val JSON_LIMIT = 2 * 1024 * 1024
        const val ITEM_LIMIT = 10_000
        val gson = GsonBuilder().serializeNulls().disableHtmlEscaping().create()
        val nativeLock = Any()

        fun requireConversion(ok: Boolean) {
            if (!ok) failConversion()
        }

        fun failConversion(): Nothing = error("YAML export conversion failed")
    }
}

internal object GroupYamlScriptNative {
    init { System.loadLibrary("group_export_js") }

    @JvmStatic external fun evaluate(script: ByteArray, input: ByteArray): ByteArray?
}
