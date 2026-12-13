package io.nekohasekai.sagernet.template

import java.text.Normalizer
import java.util.Locale

internal data class TemplateOrder(val regions: List<String>, val priority: List<String>, val protocols: List<String>)

internal class TemplateRules(
    regions: Map<String, List<String>>,
    private val flags: Map<String, String>,
    private val order: TemplateOrder,
) {
    private val regionRanks = (order.regions + regions.keys + flags.keys)
        .map(::fold).distinct().withIndex().associate { (index, region) -> region to index }
    private val protocolRanks = order.protocols.withIndex().associate { (index, protocol) -> fold(protocol) to index }
    // Unmapped nodes form a stable bucket at the template's explicit 未知 position, or last.
    private val unknownKey = BuiltInTemplates.SortKey(
        if (order.regions.any { fold(it) == "未知" }) regionRanks.getValue("未知") else Int.MAX_VALUE,
        Int.MAX_VALUE, Int.MAX_VALUE, "", emptyList(), hasRegion = false,
    )
    private val keywords = order.priority.map(::fold)
    private val byFlag = flags.entries.filter { isFlag(it.value) }.associate { canonicalFlag(it.value) to it.key }
    private val tokens = HashMap<String, Int>()
    private val phrases = HashMap<String, MutableList<Phrase>>()
    private val literals = ArrayList<Pair<String, Int>>()
    private val regionNames = regions.keys.toList()

    private data class Phrase(val rest: List<String>, val rank: Int)

    init {
        regions.entries.forEachIndexed { index, (region, aliases) ->
            for (alias in (aliases + region).distinctBy(::fold)) {
                val value = fold(alias)
                if (hasHan.containsMatchIn(value)) {
                    literals.add(value to index)
                } else {
                    val parts = word.findAll(value).map { it.value }.toList()
                    when (parts.size) {
                        0 -> Unit
                        1 -> if (parts[0] !in tokens) tokens[parts[0]] = index
                        else -> phrases.getOrPut(parts[0]) { ArrayList() }.add(Phrase(parts.drop(1), index))
                    }
                }
            }
        }
        literals.sortByDescending { it.first.length }
    }

    private fun region(name: String, folded: String): String? {
        var tokenRank = Int.MAX_VALUE
        var phraseRank = Int.MAX_VALUE
        var phraseLength = 0
        // A unit after a quantity is not an ISO country code, even in user-edited templates.
        val geography = amountInName.replace(folded, " ")
        val words = word.findAll(geography).map { it.value }.toList()
        for ((index, token) in words.withIndex()) {
            tokenRank = minOf(tokenRank, tokens[token] ?: Int.MAX_VALUE)
            // JP02 and SG27 are common, but an alias such as IN must never match inside a word.
            val letters = lettersAndNumber.matchEntire(token)?.groupValues?.get(1)
            if (letters != null) tokenRank = minOf(tokenRank, tokens[letters] ?: Int.MAX_VALUE)
            for (phrase in phrases[token].orEmpty()) {
                if ((phrase.rest.size > phraseLength || (phrase.rest.size == phraseLength && phrase.rank < phraseRank)) &&
                    phrase.rest.indices.all { words.getOrNull(index + 1 + it) == phrase.rest[it] }
                ) {
                    phraseLength = phrase.rest.size
                    phraseRank = phrase.rank
                }
            }
        }
        if (hasHan.containsMatchIn(folded)) {
            // Prefer the more specific alias, e.g. 白俄罗斯 over 俄罗斯.
            literals.firstOrNull { (literal, _) -> literal in folded }?.let { return regionNames[it.second] }
        }
        return regionNames.getOrNull(if (phraseLength > 0) phraseRank else tokenRank)
            ?: flagPattern.findAll(name).firstNotNullOfOrNull { byFlag[canonicalFlag(it.value)] }
    }

    fun name(name: String): String {
        if (name.isBlank() || existingFlag.containsMatchIn(name)) return name
        val folded = fold(name)
        if (isNotice(folded)) return name
        val flag = flags[region(name, folded)]?.takeIf(::isFlag) ?: return name
        return "$flag $name"
    }

    fun key(name: String, protocol: String = ""): BuiltInTemplates.SortKey {
        val folded = fold(name)
        val core = existingFlag.replace(folded, " ")
        if (isNotice(core)) return noticeKey
        val region = region(name, folded) ?: return unknownKey
        return BuiltInTemplates.SortKey(
            regionRanks[fold(region)] ?: regionRanks.size,
            keywords.indexOfFirst { it in folded }.takeIf { it >= 0 } ?: keywords.size,
            protocolRanks[fold(protocol.trim())] ?: protocolRanks.size,
            coreSeparators.replace(core, " ").trim(),
            digits.findAll(core).map { it.value.trimStart('0').ifEmpty { "0" } }.toList(),
            core.substringBefore('|', "").trim(),
        )
    }

    companion object {
        private val regional = "[\\x{1F1E6}-\\x{1F1FF}]"
        private val flagPattern = Regex("$regional{2}|🏴[\\x{E0020}-\\x{E007E}]+\\x{E007F}|[🏴🏳🚩🎌🏁](?:\\uFE0F)?")
        private val existingFlag = Regex("${flagPattern.pattern}|$regional|🌐")
        private val noticeKey = BuiltInTemplates.SortKey(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, "", emptyList(), isNotice = true)
        private val infoPrefix = Regex("^(?:剩余流量|已用流量|总流量|套餐到期|订阅到期|流量重置|到期时间|(?:订阅)?公告|官方网站|官网|" +
            "(?:(?:remaining|used|total)\\s+traffic|expires?|expiry)(?=[:\\s]|$))")
        private val infoHeading = Regex("^(?:续费(?:地址|链接)?|售后(?:服务)?|(?:联系|在线)?客服|官方群|" +
            "official\\s+(?:website|site)|renewal|customer\\s+(?:service|support)|support)\\s*(?:[\\]\\)】]\\s*)?(?=[:=]|$)")
        private val infoText = Regex("更新\\s*(?:下\\s*)?订阅|续费\\s*(?:官网|网址|地址|链接)|(?:售后\\s*)?qq\\s*群")
        private val infoContact = Regex("(?:官网|续费|售后|客服|官方群)\\s*[:=]\\s*(?:https?://|[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}\\b|[0-9]{5,})")
        private val labelDecoration = Regex("^[\\s\\p{S}\\p{M}\\[\\(【]+")
        private const val TRAFFIC_AMOUNT = "[0-9]+(?:\\.[0-9]+)?\\s*(?:[kmgt]i?b)"
        private val amountInName = Regex("(?<![a-z0-9])$TRAFFIC_AMOUNT(?![a-z0-9])")
        // Require an actual quantity. A node called “Traffic relay” is not a quota notice.
        private val trafficBalance = Regex("(?:(?:traffic|流量)\\s*[:=]\\s*)?$TRAFFIC_AMOUNT(?:\\s*[/|]\\s*$TRAFFIC_AMOUNT)?")

        private fun isNotice(core: String): Boolean {
            val label = labelDecoration.replace(core.trim(), "")
            // Bare quota figures can contain GB (a region alias), but a quota-like suffix on a
            // real node such as "新加坡隧道 10GB" is not enough to treat it as a notice.
            return infoPrefix.containsMatchIn(label) || infoHeading.containsMatchIn(label) ||
                infoText.containsMatchIn(label) || infoContact.containsMatchIn(label) || trafficBalance.matches(label)
        }
        private const val LATIN = "a-z\\u00C0-\\u024F\\u1E00-\\u1EFF"
        private val word = Regex("[$LATIN\\p{Nd}]+")
        private val lettersAndNumber = Regex("([$LATIN]+)[0-9]+[a-z]?")
        private val hasHan = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")
        private val coreSeparators = Regex("[0-9_\\p{Z}\\s-]+")
        private val digits = Regex("[0-9]+")

        fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        fun isFlag(text: String): Boolean = flagPattern.matches(text)
        fun canonicalFlag(text: String): String = text.replace("\uFE0F", "")
    }
}
