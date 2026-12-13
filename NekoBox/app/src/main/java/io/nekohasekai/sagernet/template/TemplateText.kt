package io.nekohasekai.sagernet.template

import io.nekohasekai.sagernet.template.BuiltInTemplates.Kind
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

internal object TemplateText {
    const val MAX_BYTES = 256 * 1024

    fun parse(kind: Kind, text: String): Any? = when (kind) {
        Kind.SCRIPT -> null // Text for the editor only. No scripting engine is involved.
        Kind.FILTER -> null // Literal, case-insensitive node name keywords.
        Kind.CONFIG -> map(text).also { require(it.isNotEmpty()) }
        Kind.REGION -> map(text).mapValues { (_, value) -> strings(value) }
        Kind.FLAG -> map(text).mapValues { (_, value) ->
            require(value is String && (TemplateRules.isFlag(value) || value == "🌐"))
            value
        }.also { flags ->
            require(flags.values.map(TemplateRules::canonicalFlag).toSet().size == flags.size)
        }
        Kind.ORDER -> parseOrder(text)
    }

    private fun parseOrder(text: String): TemplateOrder {
        val root = document(text)
        if (root is List<*>) return TemplateOrder(strings(root), emptyList(), emptyList())
        val fields = if (root == null && text.lineSequence().all { it.isBlank() || it.trimStart().startsWith('#') }) {
            emptyMap()
        } else mapping(root)
        require(fields.keys.all { it == "regions" || it == "priority" || it == "protocols" })
        fun field(name: String) = if (name in fields) strings(fields[name]) else emptyList()
        return TemplateOrder(field("regions"), field("priority"), field("protocols"))
    }

    private fun map(text: String): Map<String, Any?> = mapping(document(text))

    private fun document(text: String): Any? {
        val loader = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            maxAliasesForCollections = 0
            nestingDepthLimit = 20
            codePointLimit = MAX_BYTES
        }
        return Yaml(SafeConstructor(loader)).load<Any?>(text)
    }

    private fun mapping(root: Any?): Map<String, Any?> {
        require(root is Map<*, *>)
        return root.entries.associate { (key, value) ->
            require(key is String && key.isNotBlank() && key == key.trim())
            key to value
        }
    }

    private fun strings(value: Any?): List<String> {
        require(value is List<*>)
        val items = value.map {
            require(it is String && it.isNotBlank() && it == it.trim())
            it
        }
        require(items.map(TemplateRules::fold).toSet().size == items.size)
        return items
    }
}
