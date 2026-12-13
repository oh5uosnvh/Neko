package io.nekohasekai.sagernet.ui

import java.util.regex.PatternSyntaxException

internal object GroupNameOrder {
    sealed interface Search {
        data object Closed : Search
        data class ByName(override val query: String = "") : Search

        val isOpen: Boolean get() = this != Closed
        val query: String get() = ""

        fun type(text: String): Search = if (isOpen) ByName(text) else this
    }

    data class Cluster<T>(val label: String, val members: List<T>)

    /** Each top-level regex alternative is a separate section, in the order typed. */
    fun <T> searchClusters(
        rows: List<T>, query: String, name: (T) -> String, checkActive: () -> Unit = {},
    ): List<Cluster<T>> {
        val terms = alternatives(query)
        val patterns = terms.map { term ->
            checkActive()
            try {
                Regex(term, RegexOption.IGNORE_CASE)
            } catch (_: PatternSyntaxException) {
                // Treat an unfinished expression as literal until the user completes it.
                null
            } catch (_: StackOverflowError) {
                null
            }
        }
        val matches = List(terms.size) { ArrayList<T>() }
        for (row in rows) {
            checkActive()
            val label = SearchableName(name(row))
            val first = terms.indices.firstOrNull { index ->
                val pattern = patterns[index]
                if (pattern == null) label.contains(terms[index])
                else label.matches(pattern)
            }
            if (first != null) matches[first].add(row)
        }
        return terms.indices.mapNotNull { i ->
            matches[i].takeIf { it.isNotEmpty() }?.let { Cluster(terms[i], it) }
        }
    }

    private fun alternatives(query: String): List<String> = buildList {
        var start = 0
        var groupDepth = 0
        var classDepth = 0
        var quoted = false
        var index = 0
        while (index < query.length) {
            val symbol = query[index++]
            if (symbol == '\\' && index < query.length) {
                val next = query[index]
                if (!quoted || next == 'E') {
                    when {
                        !quoted && next == 'Q' -> quoted = true
                        quoted && next == 'E' -> quoted = false
                    }
                    index++
                }
            } else if (!quoted) when (symbol) {
                '[' -> classDepth++
                ']' -> if (classDepth > 0) classDepth-- else Unit
                '(' -> if (classDepth == 0) groupDepth++ else Unit
                ')' -> if (classDepth == 0 && groupDepth > 0) groupDepth-- else Unit
                '|' -> if (classDepth == 0 && groupDepth == 0) {
                    add(query.substring(start, index - 1).trim())
                    start = index
                } else Unit
            }
        }
        add(query.substring(start).trim())
    }.filter { it.isNotEmpty() }.distinct()

    /** Put the search sections at the first hit, keeping all other groups in original order. */
    fun <T> stackMatches(source: List<T>, sections: List<Cluster<T>>): List<T> {
        val ordered = sections.flatMap { it.members }
        val selected = ordered.toHashSet()
        val first = source.indexOfFirst { it in selected }
        if (first < 0) return source
        return source.take(first) + ordered + source.drop(first).filterNot { it in selected }
    }

    /** Render runs in the proposed save order. Unmatched runs need their own heading,
     * including when they occur between two families or after the last family. */
    fun <T> previewText(ordered: List<T>, sections: List<Cluster<T>>, unclassified: String, name: (T) -> String): String {
        val membership = HashMap<T, Cluster<T>>()
        for (section in sections) section.members.forEach { membership[it] = section }
        return buildString {
            var previous: Cluster<T>? = null
            for (row in ordered) {
                val section = membership[row]
                if (isEmpty() || section !== previous) {
                    if (isNotEmpty()) appendLine()
                    appendLine(section?.label ?: unclassified)
                }
                appendLine("  · ${name(row)}")
                previous = section
            }
        }.trimEnd('\n')
    }

    /** A drag or classification on the normal page permutes only its visible slots. */
    fun replaceVisibleSlots(allIds: List<Long>, visibleOrder: List<Long>): List<Long> {
        val visibleIds = visibleOrder.toHashSet()
        val ordered = visibleOrder.iterator()
        return allIds.map { if (it in visibleIds) ordered.next() else it }
    }

    /** Explicit delay so six retained cards move at 0, 50, 100, 150, 200, 250 ms. */
    fun retainedMoveDelay(index: Int): Long = index * 50L
}
