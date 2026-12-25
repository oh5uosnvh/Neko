package io.nekohasekai.sagernet.ui

import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object BatchSubscriptionLinks {
    const val MAX_LINKS = 64
    const val MAX_LINK_CHARS = 4096
    const val MAX_INPUT_CHARS = 65_536

    sealed interface Result {
        class Valid(val links: List<String>) : Result
        data object Empty : Result
        data object TooLong : Result
        data object TooMany : Result
        data class InvalidLine(val line: Int) : Result
    }

    fun parse(input: CharSequence): Result {
        if (input.length > MAX_INPUT_CHARS) return Result.TooLong
        val normalized = normalizePastedUrls(input.toString())
        val links = ArrayList<String>()
        for ((index, raw) in normalized.lineSequence().withIndex()) {
            val link = raw.trim().toString()
            if (link.isEmpty()) continue
            if (links.size >= MAX_LINKS) return Result.TooMany
            if (!isValid(link)) return Result.InvalidLine(index + 1)
            links.add(link)
        }
        return if (links.isEmpty()) Result.Empty else Result.Valid(links.distinct())
    }

    internal fun normalizePastedUrls(input: String): String {
        val scheme = Regex("(?i)https?://")
        return input.lineSequence().joinToString("\n") { line ->
            val matches = scheme.findAll(line).toList()
            if (matches.size <= 1) line else buildString {
                append(line.substring(0, matches.first().range.first))
                for (index in matches.indices) {
                    if (index > 0) append('\n')
                    val start = matches[index].range.first
                    val end = matches.getOrNull(index + 1)?.range?.first ?: line.length
                    append(line.substring(start, end))
                }
            }
        }
    }

    private fun isValid(link: String): Boolean {
        if (link.length > MAX_LINK_CHARS || link.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) {
            return false
        }
        if (!link.startsWith("http://", ignoreCase = true) && !link.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val uri = try {
            URI(link)
        } catch (_: URISyntaxException) {
            return false
        }
        // Require real authority syntax; OkHttp validates the host and port as used by the updater.
        return !uri.rawAuthority.isNullOrEmpty() && link.toHttpUrlOrNull() != null
    }
}
