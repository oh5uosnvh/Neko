package io.nekohasekai.sagernet.group

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.composer.Composer
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.events.CollectionEndEvent
import org.yaml.snakeyaml.events.CollectionStartEvent
import org.yaml.snakeyaml.events.DocumentEndEvent
import org.yaml.snakeyaml.events.Event
import org.yaml.snakeyaml.events.MappingEndEvent
import org.yaml.snakeyaml.events.MappingStartEvent
import org.yaml.snakeyaml.events.ScalarEvent
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.events.StreamEndEvent
import org.yaml.snakeyaml.parser.Parser
import org.yaml.snakeyaml.parser.ParserImpl
import org.yaml.snakeyaml.reader.StreamReader
import org.yaml.snakeyaml.resolver.Resolver
import java.io.Reader
import java.io.StringReader

/** Only explicit resolver settings from the YAML header, independent of the nodes below it. */
internal object LocalDnsHeader {
    fun inspect(source: String): GroupDnsPolicy = inspect(StringReader(source), source.take(100))

    fun inspect(source: Reader, beginning: String): GroupDnsPolicy = policy(read(source), beginning)

    /** An existing editor view or snapshot is authoritative, including an empty policy. */
    fun active(editor: GroupDnsPolicy?, snapshot: StoredSubscriptionConfig?, importedDns: String?): GroupDnsPolicy =
        editor ?: snapshot?.configurationText?.let(::inspect) ?: inspectPersisted(importedDns)

    private fun inspectPersisted(dns: String?): GroupDnsPolicy = if (dns == null) GroupDnsPolicy.Empty else try {
        GroupDnsPolicy.fromLocalHeader(GroupHosts.loadDocument(dns))
    } catch (_: IllegalArgumentException) {
        GroupDnsPolicy.Empty
    }

    private fun policy(dns: Map<*, *>?, beginning: String): GroupDnsPolicy {
        if (dns == null || GroupYamlDocument.hasTemplateDns(beginning, dns)) return GroupDnsPolicy.Empty
        return GroupDnsPolicy.fromLocalHeader(dns)
    }

    private fun read(source: Reader): Map<*, *>? {
        return try {
            val options = LoaderOptions().apply {
                codePointLimit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
                isAllowDuplicateKeys = false
                setAllowRecursiveKeys(false)
                maxAliasesForCollections = 8
                nestingDepthLimit = 20
            }
            val parser = HeaderParser(ParserImpl(StreamReader(source), options))
            val root = Composer(parser, Resolver(), options).singleNode as? MappingNode ?: return null
            val dns = root.value.filter { (it.keyNode as? ScalarNode)?.let { key ->
                key.tag == Tag.STR && key.value == "dns"
            } == true }.singleOrNull()?.valueNode as? MappingNode ?: return null
            // Construct only the explicit DNS mapping, never an unrelated header value or root merge.
            object : SafeConstructor(options) {
                fun readDns(): Map<*, *>? = constructDocument(dns) as? Map<*, *>
            }.readDns()
        } catch (_: RuntimeException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    /** Close the root at the `proxies` key before requesting its value. YAML events distinguish
     * real keys from nested keys, comments and scalar contents (also in flow-style mappings). */
    private class HeaderParser(private val source: Parser) : Parser {
        private var depth = 0
        private var rootMapping = false
        private var rootKey = true
        private var tail: ArrayDeque<Event>? = null

        override fun peekEvent(): Event? {
            tail?.let { return it.firstOrNull() }
            val event = source.peekEvent()
            if (rootMapping && depth == 1 && rootKey && event is ScalarEvent && event.value == "proxies") {
                val mark = event.startMark
                tail = ArrayDeque(listOf(MappingEndEvent(mark, mark), DocumentEndEvent(mark, mark, false),
                    StreamEndEvent(mark, mark)))
                return tail?.firstOrNull()
            }
            return event
        }

        override fun checkEvent(id: Event.ID): Boolean = peekEvent()?.`is`(id) == true

        override fun getEvent(): Event? {
            val event = peekEvent() ?: return null
            tail?.let { return it.removeFirst() }
            source.event
            when (event) {
                is CollectionStartEvent -> {
                    if (depth == 0) {
                        rootMapping = event is MappingStartEvent
                        rootKey = true
                    }
                    if (depth == 1) rootKey = !rootKey
                    depth++
                }
                is CollectionEndEvent -> depth--
                is ScalarEvent -> if (depth == 1) rootKey = !rootKey
                else -> if (depth == 1 && event.`is`(Event.ID.Alias)) rootKey = !rootKey
            }
            return event
        }
    }
}
