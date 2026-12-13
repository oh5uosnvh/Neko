package io.nekohasekai.sagernet.ui

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

/** Keep the editor's original text while checking the object form used by JSON profiles. */
internal fun validateJsonProfileConfig(text: String) {
    if (text.isBlank()) return
    JsonReader(text.reader()).use { reader ->
        reader.strictness = Strictness.STRICT
        reader.beginObject()
        while (reader.hasNext()) {
            reader.nextName()
            reader.skipValue()
        }
        reader.endObject()
        check(reader.peek() == JsonToken.END_DOCUMENT)
    }
}
