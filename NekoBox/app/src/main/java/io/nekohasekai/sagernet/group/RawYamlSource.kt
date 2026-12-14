package io.nekohasekai.sagernet.group

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/** Classifies the source without normalizing or rendering its original text. */
internal object RawYamlSource {
    fun retain(content: String): String? {
        val cleaned = content.removePrefix("\uFEFF")
        val json = runCatching {
            JsonReader(StringReader(cleaned)).use { reader ->
                reader.strictness = Strictness.STRICT
                reader.skipValue()
                reader.peek() == JsonToken.END_DOCUMENT
            }
        }.getOrDefault(false)
        if (json) return null // JSON is not exposed as a YAML-source export.
        return GroupYamlDocument.originalClashYaml(content)
    }
}
