package io.nekohasekai.sagernet.group

import com.google.common.net.InternetDomainName
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import java.net.URLDecoder

internal object SubscriptionNames {
    const val FALLBACK = "my group"

    private val legacyPlaceholder = Regex("Subscription #[0-9]{13}")
    private val bodyTitle = Regex("""^[\t ]*#[\t ]*profile-title[\t ]*:[\t ]*(.*)$""", RegexOption.IGNORE_CASE)
    private val percentEscape = Regex("%[0-9a-fA-F]{2}")
    private val formatSuffixes = setOf("yaml", "yml", "json", "txt", "conf", "ini", "toml", "csv", "wg", "base64", "zip")
    private val dispositionParameter = Regex(""";[\t ]*([^=;\s]+)[\t ]*=[\t ]*(?:"((?:\\.|[^"\\])*)"|([^";]*))(?=[\t ]*(?:;|$))""")
    private val quotedPair = Regex("""\\(["\\])""")

    // Keep the fallback out of storage for new unnamed subscriptions. This lets a later
    // refresh discover a title while preserving a user who deliberately types "my group".
    fun needsTitle(name: String?): Boolean = name.isNullOrBlank() || legacyPlaceholder.matches(name)

    fun explicitTitle(name: String?): String? = name?.takeUnless { it.isBlank() }

    fun displayName(name: String?): String = if (needsTitle(name)) FALLBACK else name!!

    fun afterRefresh(current: String?, suggested: String?): String? =
        if (needsTitle(current)) suggested ?: current else current

    fun fromLocalFile(displayName: String?): String? =
        autoTitle(displayName?.substringAfterLast('/')?.substringAfterLast('\\'), localFile = true)

    // Inspect only the tail. Downloaders can insert a copy number before, after, or
    // between extensions. Preserve its spelling (including spaces and leading zeros).
    private fun autoTitle(raw: String?, localFile: Boolean = false): String? {
        val title = validTitle(raw) ?: return null
        var end = title.length
        val numbers = mutableListOf<String>()
        var removed = false
        while (end > 0) {
            if (title[end - 1] == ')') {
                var i = end - 1
                while (i > 0 && title[i - 1] in '0'..'9') i--
                if (i < end - 1 && i > 0 && title[i - 1] == '(') {
                    i--
                    while (i > 0 && title[i - 1] == ' ') i--
                    numbers += title.substring(i, end)
                    end = i
                    continue
                }
            }
            val dot = title.lastIndexOf('.', end - 1)
            if (dot < 0) break
            val suffix = title.substring(dot + 1, end)
            if (suffix.lowercase() !in formatSuffixes) {
                // Only actual local files historically dropped an unfamiliar extension.
                // Never apply that fallback after removing a format, or to a version/domain.
                if (!localFile || removed || suffix.isEmpty() || !suffix.all(Char::isLetter) ||
                    (InternetDomainName.isValid(suffix) && InternetDomainName.from(suffix).hasPublicSuffix())) break
                end = dot
                removed = true
                break
            }
            end = dot
            removed = true
        }
        if (!removed) return title
        val stem = validTitle(title.substring(0, end)) ?: return null
        return stem + numbers.asReversed().joinToString("")
    }

    fun fromLinkHints(name: String?, fragment: String?): String? = autoTitle(name) ?: autoTitle(fragment)

    fun fromUrl(link: String?): String? = link?.toHttpUrlOrNull()?.let { url ->
        fromLinkHints(url.queryParameter("name"), url.fragment)
    }

    fun forBatchFile(prefix: String?, file: String?, index: Int): String =
        batchName(prefix, fromLocalFile(file), index) ?: index.toString()

    fun forBatchUrl(prefix: String?, link: String, index: Int): String? =
        batchName(prefix, fromUrl(link), index)

    private fun batchName(prefix: String?, hint: String?, index: Int): String? =
        explicitTitle(prefix)?.trim()?.let { "$it · ${hint ?: index}" } ?: hint

    // A path already distinguishes a subscription from this client's root-only HTTP
    // proxy format. For root URLs, a non-proxy query (e.g. ?token=...) is a useful hint.
    fun isSubscriptionUrl(url: HttpUrl): Boolean = url.encodedPath != "/" ||
        (url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() &&
            url.queryParameterNames.any { it.isNotEmpty() && !it.equals("sni", ignoreCase = true) })

    fun fromResponse(body: String, profileTitle: String, contentDisposition: String): String? =
        body.removePrefix("\uFEFF").lineSequence().firstNotNullOfOrNull { line ->
            bodyTitle.matchEntire(line)?.groupValues?.get(1)?.let(::decodeProfileTitle)
        } ?: decodeProfileTitle(profileTitle) ?: fromDisposition(contentDisposition)

    private fun decodeProfileTitle(raw: String): String? {
        val title = raw.trim()
        val decoded = if (title.startsWith("base64:", ignoreCase = true)) {
            title.substringAfter(':').trim().decodeBase64()?.utf8()
        } else {
            decodeOptionalEscapes(title)
        }
        return autoTitle(decoded)
    }

    private fun fromDisposition(header: String): String? {
        val parameters = dispositionParameter.findAll(header).map { match ->
            val value = match.groups[2]?.value?.let { quotedPair.replace(it, "$1") }
                ?: match.groupValues[3]
            match.groupValues[1] to value.trim()
        }.toList()
        fun filenameTitle(value: String?): String? {
            return autoTitle(value?.substringAfterLast('/')?.substringAfterLast('\\'))
        }
        return parameters.firstNotNullOfOrNull { (name, value) ->
            if (!name.equals("filename*", ignoreCase = true)) return@firstNotNullOfOrNull null
            val parts = value.split('\'', limit = 3)
            if (parts.size != 3 || !parts[0].equals("UTF-8", ignoreCase = true)) return@firstNotNullOfOrNull null
            filenameTitle(percentDecode(parts[2]))
        } ?: parameters.firstNotNullOfOrNull { (name, value) ->
            if (name.equals("filename", ignoreCase = true)) filenameTitle(decodeOptionalEscapes(value)) else null
        }
    }

    private fun decodeOptionalEscapes(value: String): String? =
        if (percentEscape.containsMatchIn(value)) percentDecode(value) else value

    private fun percentDecode(value: String): String? = try {
        // HTTP metadata is URI-encoded, not HTML form data. A literal plus must survive.
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun validTitle(value: String?): String? = value?.takeIf { raw ->
        raw.none { it.isISOControl() || it == '\uFFFD' || it == '\u2028' || it == '\u2029' }
    }?.trim()?.takeIf { title ->
        title.isNotEmpty() && title != "." && title != ".." && !legacyPlaceholder.matches(title) &&
            !title.contains("://")
    }
}
