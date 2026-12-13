package io.nekohasekai.sagernet.group

internal object LegacySubscriptionFilter {
    fun compile(mode: Int, pattern: String): Regex? {
        if (mode == 0 || pattern.isBlank()) return null
        require(mode in 1..2 && pattern.length <= 512) { "Unsupported subscription name filter" }
        return try { Regex(pattern) } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid subscription name filter")
        }
    }

    fun <T> select(items: List<T>, mode: Int, pattern: String, name: (T) -> String): List<T> {
        val filter = compile(mode, pattern) ?: return items
        return items.filter { filter.containsMatchIn(name(it)) == (mode == 1) }
    }
}
