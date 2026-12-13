package io.nekohasekai.sagernet.ui

import android.content.Context
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.template.BuiltInTemplates
import java.nio.charset.CharacterCodingException

internal object NodeFilterPolicy {
    fun activeKeywords(enabled: Boolean, read: () -> List<String>): List<String> =
        if (enabled) read() else emptyList()

    // null rejects the action without writing to preferences.
    fun toggledState(enabled: Boolean, read: () -> List<String>): Boolean? = when {
        enabled -> false
        read().isNotEmpty() -> true
        else -> null
    }
}

internal fun nodeFilterKeywords(context: Context): List<String> = try {
    NodeNameSearch.keywords(BuiltInTemplates.read(context, BuiltInTemplates.Kind.FILTER))
} catch (error: BuiltInTemplates.TemplateException) {
    Logs.w(error)
    emptyList()
} catch (error: CharacterCodingException) {
    Logs.w(error)
    emptyList()
}
