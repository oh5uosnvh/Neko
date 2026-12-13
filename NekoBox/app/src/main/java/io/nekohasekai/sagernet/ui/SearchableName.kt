package io.nekohasekai.sagernet.ui

import java.text.Normalizer

/** Keep the original spelling available to regexes (including explicit Unicode classes).
 * Only project the subject, never compatibility-normalize regex syntax. */
internal class SearchableName(private val original: String) {
    private val compatible = Normalizer.normalize(original, Normalizer.Form.NFKC)

    fun contains(term: String): Boolean = original.contains(term, ignoreCase = true) ||
        (compatible != original && compatible.contains(term, ignoreCase = true))

    fun matches(regex: Regex): Boolean = try {
        val budget = Budget()
        regex.containsMatchIn(Bounded(original, budget)) ||
            (compatible != original && regex.containsMatchIn(Bounded(compatible, budget)))
    } catch (_: WorkLimit) {
        false
    } catch (_: StackOverflowError) {
        false
    }

    private object WorkLimit : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private class Budget(var left: Int = 8192)

    private class Bounded(private val value: String, private val budget: Budget) : CharSequence {
        override val length get() = value.length
        override fun get(index: Int): Char {
            if (--budget.left < 0) throw WorkLimit
            return value[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            Bounded(value.substring(startIndex, endIndex), budget)
        override fun toString() = value
    }
}
