package io.nekohasekai.sagernet.ui

import java.text.Normalizer
import java.util.Locale

/** Name-family ordering adapted from the NekoBox-UI pre26 GroupClassification. */
internal object GroupClassification {
    private data class NameSignature(
        val exact: String,
        val exactEligible: Boolean,
        /** Candidate Latin brand keys found anywhere in the name. */
        val latinFamilies: Set<String>,
    )

    private fun normalized(value: String) =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun compact(value: String): String = normalized(value).filter { it.isLetterOrDigit() }

    // Descriptors are removed as evidence, but scanning continues so a prefix
    // such as 机场· or 魔改· cannot hide the actual brand after it.
    private val descriptors = Regex(
        "魔改|机场|网络|配置|订阅|直连|检测|测试|测活|佛法|admin|fofa|test|备用|节点|自建|聚合|高速|流量|到期|套餐|剩余|专线|加速器?|vpn|cloud|network|net",
        RegexOption.IGNORE_CASE,
    )
    private val hanRun = Regex("[\\p{IsHan}]{2,}")
    private val latinRun = Regex("[\\p{IsLatin}\\p{N}]+")
    private val repeatedLatin = Regex("([a-z])\\1+")
    private val versionSuffix = Regex("[\\s_.-]*(?:v|ver|version|no)?[0-9]{1,4}$", RegexOption.IGNORE_CASE)

    private fun foldLatin(value: String): String =
        value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.replace(repeatedLatin, "$1")

    private fun latinFamilies(value: String): Set<String> {
        val raw = latinRun.findAll(normalized(value)).map { foldLatin(it.value) }.toList()
        val usable = raw.filter { it.count { c -> c in 'a'..'z' } >= 2 && !descriptors.matches(it) }
        val result = linkedSetOf<String>()

        fun add(candidate: String) {
            val original = foldLatin(candidate)
            if (original.isEmpty()) return
            // Keep the complete token for brands such as 365VPN, while also
            // deriving the useful base key for ordinary suffix variants.
            if (original.count { it in 'a'..'z' } >= 2 && !descriptors.matches(original)) {
                result += original
            }
            var key = original
            // Remove generic suffixes without destroying the real brand token.
            var changed: Boolean
            do {
                changed = false
                for (suffix in listOf("vpn", "cloud", "network")) {
                    if (key.endsWith(suffix) && key.length - suffix.length >= 2) {
                        key = key.removeSuffix(suffix)
                        changed = true
                    }
                    if (key.startsWith(suffix) && key.length - suffix.length >= 2) {
                        key = key.removePrefix(suffix)
                        changed = true
                    }
                }
            } while (changed)
            key = versionSuffix.replace(key, "")
            if (key.count { it in 'a'..'z' } >= 2) result += key
        }

        usable.forEach(::add)
        // Handle view-Turbo, view Turbo, VIEW_TURBO and similar separators.
        if (usable.size > 1) add(usable.joinToString(""))
        return result
    }

    private fun signature(name: String): NameSignature {
        val exact = normalized(name)
        return NameSignature(
            exact = exact,
            exactEligible = descriptors.replace(exact, "").count(Char::isLetter) >= 2,
            latinFamilies = latinFamilies(exact),
        )
    }

    private fun related(a: NameSignature, b: NameSignature): Boolean {
        // Exact spellings can identify a mixed-script brand (易X) even without
        // two Han or two Latin letters. Numeric/descriptor-only labels cannot.
        if (a.exact == b.exact) return a.exactEligible
        if (a.latinFamilies.isEmpty() || b.latinFamilies.isEmpty()) return false
        if (a.latinFamilies.any { it in b.latinFamilies }) return true
        // Keep bounded suffix variants (ik -> ikuuu, foo -> foo-pro) while
        // requiring a real two-letter brand key on both sides.
        return a.latinFamilies.any { left -> b.latinFamilies.any { right ->
            val shorter = if (left.length <= right.length) left else right
            val longer = if (shorter == left) right else left
            shorter.length >= 2 && longer.startsWith(shorter) && longer.length - shorter.length <= 4
        } }
    }

    // Explicit user prefix: recognize punctuation/spacing variants such as
    // 魔改·X, 魔改-X, 魔 改/X and [魔改]X after NFKC normalization.
    private val leadingPunctuation = Regex("^[\\p{P}\\p{S}\\s]*")
    private val explicitMagicPrefix = Regex("^魔[\\p{P}\\p{S}\\s]*改")

    private fun hasMagicPrefix(value: String): Boolean {
        val normalized = leadingPunctuation.replace(normalized(value), "")
        return explicitMagicPrefix.containsMatchIn(normalized)
    }

    private fun <T> explicitPrefixClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        val members = source.filter { hasMagicPrefix(name(it)) }
        return if (members.size < 2) emptyList() else listOf(
            GroupNameOrder.Cluster(name(members.first()).trim(), members)
        )
    }

    /** Extract only a brand marker at the beginning of a card title.
     * Generic suffixes and operational labels are never allowed to seed a family. */
    private val seriesPrefix = Regex("""^([\p{IsHan}]+系)(?:[\p{P}\p{S}\s]|$)""")
    private fun leadingBrandKeys(value: String): Set<String> {
        val text = leadingPunctuation.replace(normalized(value), "")
        // An explicit family marker such as 花系· or 奶系· is stronger than a
        // shared substring inside another title (樱花云). Plain titles can still
        // match their decorated variants in the ordinary brand pass below.
        val prefix = seriesPrefix.find(text)?.groupValues?.get(1) ?: return emptySet()
        return setOf(prefix)
    }

    private fun <T> leadingNameClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        val index = linkedMapOf<String, MutableList<T>>()
        source.forEach { row -> leadingBrandKeys(name(row)).forEach { key -> index.getOrPut(key) { arrayListOf() }.add(row) } }
        return index.entries.filter { it.value.size >= 2 }.map { (key, members) ->
            GroupNameOrder.Cluster(key, members)
        }.sortedBy { cluster -> source.indexOf(cluster.members.first()) }
    }

    /** Contiguous Han sequences only: punctuation/Latin gaps cannot manufacture a match. */
    private fun hanTerms(value: String): Set<String> {
        val terms = linkedSetOf<String>()
        for (match in hanRun.findAll(descriptors.replace(normalized(value), " "))) {
            val run = match.value
            for (start in run.indices) for (length in 2..minOf(24, run.length - start)) {
                terms += run.substring(start, start + length)
            }
        }
        return terms
    }

    /**
     * Indexed two-or-more-character brand matching, including middle and suffix positions.
     * Every member matches the SAME term directly, never a transitive graph edge.
     * Coverage wins over a longer descriptive suffix (蓝猫 vs 蓝猫直连); on equal
     * coverage retain the longest shared brand. Root order and duplicate IDs survive.
     */
    private fun <T> hanClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        val terms = source.map { hanTerms(name(it)) }
        val index = linkedMapOf<String, MutableList<Int>>()
        terms.forEachIndexed { i, values -> values.forEach { index.getOrPut(it) { ArrayList() } += i } }
        val consumed = BooleanArray(source.size)
        val result = ArrayList<GroupNameOrder.Cluster<T>>()
        source.indices.forEach { anchor ->
            if (consumed[anchor]) return@forEach
            val options = terms[anchor].mapNotNull { term ->
                val members = index[term].orEmpty().filterNot { consumed[it] }
                if (members.size < 2) null else term to members
            }
            val chosen = options.maxWithOrNull(compareBy<Pair<String, List<Int>>> { it.second.size }
                .thenBy { it.first.length }.thenBy { -name(source[anchor]).indexOf(it.first) })
                ?: return@forEach
            chosen.second.forEach { consumed[it] = true }
            val canonical = chosen.second.firstOrNull { compact(name(source[it])) == chosen.first }
            val label = canonical?.let { name(source[it]).trim() } ?: chosen.first
            result += GroupNameOrder.Cluster(label, chosen.second.map { source[it] })
        }
        return result
    }

    /** Find explicit prefixes and repeated leading brand stems before substring matches. */
    fun <T> namedClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        if (source.size < 2) return emptyList()
        val explicit = explicitPrefixClusters(source, name)
        val explicitMembers = explicit.flatMap { it.members }.toSet()
        val remaining = source.filterNot { it in explicitMembers }
        val leading = leadingNameClusters(remaining, name)
        val leadingMembers = leading.flatMap { it.members }.toSet()
        val chinese = hanClusters(remaining.filterNot { it in leadingMembers }, name)
        val chineseMembers = chinese.flatMap { it.members }.toSet()
        val latin = boundedClusters(remaining.filterNot { it in leadingMembers || it in chineseMembers }, name)
        return (explicit + leading + chinese + latin).sortedBy { cluster ->
            source.indexOfFirst { it in cluster.members }
        }
    }

    private fun <T> boundedClusters(source: List<T>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> {
        if (source.size < 2) return emptyList()
        val signatures = source.map { signature(name(it)) }
        val consumed = BooleanArray(source.size)
        val result = ArrayList<GroupNameOrder.Cluster<T>>()
        source.indices.forEach { anchorIndex ->
            if (consumed[anchorIndex]) return@forEach
            val initialAnchor = signatures[anchorIndex]
            val candidates = source.indices.filter { index ->
                !consumed[index] && related(initialAnchor, signatures[index])
            }
            if (candidates.size < 2) return@forEach
            // Use the shortest directly-related spelling as the family anchor;
            // all accepted spellings must match this one anchor directly.
            val canonicalIndex = candidates.minWithOrNull(
                compareBy<Int> { signatures[it].latinFamilies.minOfOrNull(String::length) ?: Int.MAX_VALUE }
                    .thenBy { it }
            ) ?: return@forEach
            val anchor = signatures[canonicalIndex]
            val memberIndexes = source.indices.filter { index ->
                !consumed[index] && related(anchor, signatures[index])
            }
            if (memberIndexes.size < 2) return@forEach
            memberIndexes.forEach { consumed[it] = true }
            result += GroupNameOrder.Cluster(
                label = name(source[canonicalIndex]).trim().ifEmpty { "(unnamed)" },
                members = memberIndexes.map { source[it] },
            )
        }
        return result
    }

    private val sequenceSuffix = Regex("""(?:[\s_#.-]*(?:v|no\.?)?[0-9]{1,4})$""")

    /** Refine only the membership already chosen by the first pass. A linked map at each
     * level keeps families and exact spellings in first-seen order, and never drops IDs. */
    fun <T> refineSections(sections: List<GroupNameOrder.Cluster<T>>, name: (T) -> String): List<GroupNameOrder.Cluster<T>> =
        sections.map { section ->
            val stacks = linkedMapOf<String, LinkedHashMap<String, MutableList<T>>>()
            for (row in section.members) {
                val label = Normalizer.normalize(name(row).trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
                val exact = compact(label).ifEmpty { label }
                val stem = compact(label.replace(sequenceSuffix, ""))
                val family = if (stem.count(Char::isLetter) >= 2) stem else exact
                stacks.getOrPut(family) { linkedMapOf() }.getOrPut(exact) { arrayListOf() }.add(row)
            }
            section.copy(members = stacks.values.flatMap { it.values.flatten() })
        }

    /** Return a stable order with repeated, directly-related families contiguous. */
    fun <T> stableClusterOrder(source: List<T>, clusters: List<GroupNameOrder.Cluster<T>>): List<T> {
        if (source.size < 2) return source.toList()
        if (clusters.isEmpty()) return source.toList()
        val byItem = HashMap<T, GroupNameOrder.Cluster<T>>()
        clusters.forEach { cluster -> cluster.members.forEach { byItem[it] = cluster } }
        val emitted = HashSet<GroupNameOrder.Cluster<T>>()
        val result = ArrayList<T>(source.size)
        source.forEach { item ->
            val cluster = byItem[item]
            if (cluster == null) result += item
            else if (emitted.add(cluster)) result.addAll(cluster.members)
        }
        return result
    }
}
