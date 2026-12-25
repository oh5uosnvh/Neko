package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.ui.NodeNameSearch
import io.nekohasekai.sagernet.ui.SearchableName

enum class GroupNodeFilterScope { SUBSCRIPTION, CONFIGURATION }
enum class GroupNodeFilterMode(val code: Int) {
    NONE(0), EXCLUDE(1), INCLUDE(2), INCLUDE_AND_EXCLUDE(3);
    companion object { fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: NONE }
}

data class GroupNodeFilter(
    val mode: GroupNodeFilterMode = GroupNodeFilterMode.NONE,
    val includePattern: String = "",
    val excludePattern: String = "",
) {
    fun isEnabled() = mode != GroupNodeFilterMode.NONE

    fun validate() {
        require(includePattern.length <= MAX_PATTERN_LENGTH && excludePattern.length <= MAX_PATTERN_LENGTH) {
            "Node filter pattern is too long"
        }
        if (mode == GroupNodeFilterMode.INCLUDE || mode == GroupNodeFilterMode.INCLUDE_AND_EXCLUDE) compile(includePattern)
        if (mode == GroupNodeFilterMode.EXCLUDE || mode == GroupNodeFilterMode.INCLUDE_AND_EXCLUDE) compile(excludePattern)
    }

    /** Compiles the repository's exact search syntax once, then tests every name cheaply. */
    fun matcher(): (String) -> Boolean {
        if (!isEnabled()) return { true }
        validate()
        val include = if (mode == GroupNodeFilterMode.INCLUDE || mode == GroupNodeFilterMode.INCLUDE_AND_EXCLUDE)
            NodeNameSearch.compile(includePattern) else null
        val exclude = if (mode == GroupNodeFilterMode.EXCLUDE || mode == GroupNodeFilterMode.INCLUDE_AND_EXCLUDE)
            NodeNameSearch.compile(excludePattern) else null
        return { value ->
            val fields = listOf(SearchableName(value))
            (include?.invoke(fields) ?: true) && (exclude?.invoke(fields) != true)
        }
    }

    fun <T> filter(nodes: List<T>, name: (T) -> String): List<T> {
        if (!isEnabled()) return nodes
        val matches = try { matcher() } catch (_: IllegalArgumentException) { return nodes }
        catch (_: StackOverflowError) { return nodes }
        return nodes.filter { matches(name(it)) }
    }

    private fun compile(pattern: String) {
        require(pattern.isNotBlank()) { "Node filter pattern is empty" }
        try { Regex(pattern, RegexOption.IGNORE_CASE) }
        catch (_: IllegalArgumentException) { throw IllegalArgumentException("Invalid node filter regex") }
    }

    companion object { const val MAX_PATTERN_LENGTH = 512 }
}
