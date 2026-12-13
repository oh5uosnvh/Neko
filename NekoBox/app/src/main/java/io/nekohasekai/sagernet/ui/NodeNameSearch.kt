package io.nekohasekai.sagernet.ui

internal object NodeNameSearch {
    fun keywords(text: String): List<String> = text.lineSequence()
        .filterNot { it.trimStart().startsWith('#') }
        .flatMap { it.splitToSequence(',', '\uFF0C', '\u3001') }
        .map(String::trim).filter(String::isNotEmpty).distinct().toList()

    fun hidden(name: String, words: List<String>) = words.any { name.contains(it, ignoreCase = true) }

    fun isFailed(status: Int) = status == 2 || status == 3

    fun compile(query: String): (List<String>) -> Boolean {
        val branches = split(query).map { branch ->
            val (pattern, required) = terms(branch)
            val regex = if (pattern.isEmpty()) null else try {
                Regex(pattern, RegexOption.IGNORE_CASE)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: StackOverflowError) {
                null
            }
            { fields: List<SearchableName> ->
                // Quoted requirements describe the node name, not its server address or protocol.
                val candidates = if (required.isEmpty()) fields else fields.take(1)
                val matches = when {
                    regex != null -> candidates.any { it.matches(regex) }
                    pattern.isEmpty() -> required.isNotEmpty()
                    else -> candidates.any { it.contains(pattern) }
                }
                matches && required.all { term -> candidates.any { it.contains(term) } }
            }
        }
        return { fields ->
            val names = fields.map(::SearchableName)
            branches.any { it(names) }
        }
    }

    private fun split(query: String): List<String> = buildList {
        var start = 0
        var depth = 0
        var brackets = 0
        var escaped = false
        var quoted = false
        query.forEachIndexed { index, char ->
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == '"' && brackets == 0) quoted = !quoted
            else if (!quoted) when (char) {
                '[' -> brackets++
                ']' -> if (brackets > 0) brackets-- else Unit
                '(' -> if (brackets == 0) depth++ else Unit
                ')' -> if (brackets == 0 && depth > 0) depth-- else Unit
                '|' -> if (brackets == 0 && depth == 0) {
                    add(query.substring(start, index).trim())
                    start = index + 1
                } else Unit
            }
        }
        add(query.substring(start).trim())
    }.filter(String::isNotEmpty)

    private fun terms(branch: String): Pair<String, List<String>> {
        val plain = StringBuilder()
        val quoted = ArrayList<String>()
        var quote: StringBuilder? = null
        var escaped = false
        var brackets = 0
        for (char in branch) {
            if (escaped) {
                if (quote == null) plain.append('\\')
                (quote ?: plain).append(char)
                escaped = false
            } else if (char == '\\') escaped = true
            else if (char == '"' && brackets == 0) {
                val current = quote
                if (current == null) quote = StringBuilder()
                else {
                    current.toString().takeIf(String::isNotBlank)?.let(quoted::add)
                    quote = null
                }
            } else {
                if (quote == null && char == '[') brackets++
                if (quote == null && char == ']' && brackets > 0) brackets--
                (quote ?: plain).append(char)
            }
        }
        if (escaped) (quote ?: plain).append('\\')
        // An unfinished quote is treated as a literal AND term while typing.
        quote?.toString()?.takeIf(String::isNotBlank)?.let(quoted::add)
        return plain.toString().trim() to quoted
    }
}
