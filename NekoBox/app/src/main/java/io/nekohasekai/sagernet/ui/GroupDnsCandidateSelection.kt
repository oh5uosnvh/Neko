package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy

internal fun selectedPolicyEndpoints(current: String): String {
    if (!GroupDnsPolicy.isYaml(current)) return ""
    val policy = runCatching { GroupDnsPolicy.parse(current) }.getOrNull() ?: return ""
    return (listOf(policy.servers) + policy.serverRules.values + policy.rules.values).flatten().distinct().joinToString("\n")
}

/** Keep each source rule and its own fallback order; never save a scoped URL as a group default. */
internal fun mergeDetectedPolicy(current: String, source: GroupDnsPolicy, selected: Set<String>): String {
    val existing = when {
        GroupDnsPolicy.isYaml(current) -> GroupDnsPolicy.parse(current)
        current.isBlank() -> GroupDnsPolicy.Empty
        else -> GroupDnsPolicy(servers = current.lineSequence().map(String::trim)
            .filter(String::isNotEmpty).distinct().toList())
    }
    fun merge(saved: Map<String, List<String>>, candidates: Map<String, List<String>>) =
        linkedMapOf<String, List<String>>().apply {
            // Selection filters the chain; it must not reorder or deduplicate the source.
            candidates.forEach { (pattern, chain) ->
                chain.filter { it in selected }.takeIf { it.isNotEmpty() }?.let { put(pattern, it) }
            }
            saved.forEach { (pattern, chain) -> if (pattern !in candidates) put(pattern, chain) }
        }
    val servers = if (source.servers.isEmpty()) existing.servers else
        source.servers.filter { it in selected } + existing.servers.filterNot { it in source.servers }
    return GroupDnsPolicy(merge(existing.rules, source.rules), merge(existing.serverRules, source.serverRules),
        servers, existing.bootstrap).toEditorText()
}

/** Only the validated, node-scoped resolver chain can fill DoH automatically. */
internal fun detectedDohDraft(profile: ClashDnsCandidates.Profile): String = profile.auto.joinToString("\n")

internal fun recommendedDohDraft(profile: ClashDnsCandidates.Profile): String = profile.recommended.joinToString("\n")

/** Keep the existing scoped preview and include the same proxy rows Smart checks. */
internal fun localDnsPreview(profile: ClashDnsCandidates.Profile): String {
    val scoped = profile.privatePolicy
    val servers = if (profile.truncated) emptyList() else profile.proxyAuto.ifEmpty {
        profile.rows.filter { it.category == ClashDnsCandidates.Category.PROXY && it.defaultInLocalPicker }
            .mapNotNull { it.selectable }.distinct()
    }
    val preview = GroupDnsPolicy(scoped.rules, scoped.serverRules, servers, scoped.bootstrap).toEditorText()
    return if (runCatching { if (preview.isNotEmpty()) GroupDnsPolicy.parse(preview) }.isSuccess) preview
    else scoped.toEditorText()
}

/** Apply the chosen order to candidate slots while keeping unlisted manual resolvers. */
internal fun mergeDetectedDoh(current: String, chosen: String, selectable: Set<String>): String {
    val ordered = current.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val choices = chosen.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val remaining = choices.iterator()
    return buildList {
        for (endpoint in ordered) {
            if (endpoint !in selectable) add(endpoint)
            else if (remaining.hasNext()) add(remaining.next())
        }
        while (remaining.hasNext()) add(remaining.next())
    }.joinToString("\n")
}

/** Interactive full-DNS picker: one choice per source row, even if two fields use the same URL. */
internal class LocalDnsRowSelection(
    private val profile: ClashDnsCandidates.Profile,
    current: String,
    suggestDefaults: Boolean,
) {
    private val existing = when {
        GroupDnsPolicy.isYaml(current) -> GroupDnsPolicy.parse(current)
        else -> GroupDnsPolicy(servers = current.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList())
    }
    private val selected = linkedSetOf<Int>()
    // A comma selector is one source row, but a saved override may adopt only
    // some of its domains. Merely reopening/confirming must not broaden it.
    private val selectedPatterns = mutableMapOf<Int, List<String>>()
    private val nodeDefaults = setOf(ClashDnsCandidates.Category.PROXY, ClashDnsCandidates.Category.NAMESERVER,
        ClashDnsCandidates.Category.FALLBACK, ClashDnsCandidates.Category.DIRECT)
    private val defaultRows = profile.rows.indices.filter { profile.rows[it].defaultInLocalPicker }
    private val hadSelection: Boolean

    init {
        profile.rows.forEachIndexed { index, row ->
            val endpoint = row.selectable ?: return@forEachIndexed
            val saved = when (row.category) {
                ClashDnsCandidates.Category.POLICY -> row.patterns.any { endpoint in existing.rules[it].orEmpty() }
                ClashDnsCandidates.Category.PROXY_POLICY -> row.patterns.any { endpoint in existing.serverRules[it].orEmpty() }
                ClashDnsCandidates.Category.BOOTSTRAP -> endpoint in existing.bootstrap
                else -> row.category in nodeDefaults && endpoint in existing.servers
            }
            if (saved) {
                selected.add(index)
                if (row.isNodePolicy) {
                    val rules = if (row.category == ClashDnsCandidates.Category.POLICY) existing.rules else existing.serverRules
                    selectedPatterns[index] = row.patterns.filter { endpoint in rules[it].orEmpty() }
                }
            }
        }
        hadSelection = selected.isNotEmpty()
        if (suggestDefaults) defaultRows.forEach { setChecked(it, true) }
    }

    fun checked(index: Int) = index in selected

    fun setChecked(index: Int, value: Boolean) {
        if (value && profile.rows.getOrNull(index)?.selectable != null) {
            selected.add(index)
            selectedPatterns.remove(index) // Explicitly checking adopts the entire source row.
        } else {
            selected.remove(index)
            selectedPatterns.remove(index)
        }
    }

    fun clear() { selected.clear(); selectedPatterns.clear() }
    fun selectSmart() { clear(); defaultRows.forEach { setChecked(it, true) } }
    fun canConfirm() = selected.isNotEmpty() || hadSelection
    fun endpoints() = profile.rows.mapIndexedNotNull { index, row -> row.selectable.takeIf { index in selected } }.toSet()

    fun editorText(): String {
        fun mergeRules(saved: Map<String, List<String>>, category: ClashDnsCandidates.Category): Map<String, List<String>> {
            val source = linkedMapOf<String, MutableList<String>>()
            profile.rows.forEachIndexed { index, row ->
                val endpoint = row.selectable ?: return@forEachIndexed
                if (row.category == category) row.patterns.forEach { pattern ->
                    val chain = source.getOrPut(pattern) { mutableListOf() }
                    if (index in selected && (selectedPatterns[index]?.contains(pattern) != false)) chain.add(endpoint)
                }
            }
            return buildMap {
                source.forEach { (pattern, chain) -> if (chain.isNotEmpty()) put(pattern, chain) }
                saved.forEach { (pattern, chain) -> if (pattern !in source) put(pattern, chain) }
            }
        }
        fun mergeList(saved: List<String>, categories: Set<ClashDnsCandidates.Category>): List<String> {
            val source = profile.rows.withIndex().filter { it.value.category in categories && it.value.selectable != null }
            val candidates = source.mapNotNull { it.value.selectable }.toSet()
            return (source.filter { it.index in selected }.mapNotNull { it.value.selectable } +
                saved.filterNot { it in candidates }).distinct()
        }
        return GroupDnsPolicy(mergeRules(existing.rules, ClashDnsCandidates.Category.POLICY),
            mergeRules(existing.serverRules, ClashDnsCandidates.Category.PROXY_POLICY),
            mergeList(existing.servers, nodeDefaults),
            mergeList(existing.bootstrap, setOf(ClashDnsCandidates.Category.BOOTSTRAP))).toEditorText().also { text ->
                if (text.isNotEmpty()) GroupDnsPolicy.parse(text)
            }
    }
}

/** One ordered selection even when the same resolver appears in several categories. */
internal class GroupDnsCandidateSelection(
    profile: ClashDnsCandidates.Profile,
    initialEndpoints: String,
    suggestDefaults: Boolean = false,
) {
    private val selectable = profile.rows.mapNotNull { it.selectable }.toSet()
    private val smart = profile.smart.filter { it in selectable }
    private val selected = if (suggestDefaults && initialEndpoints.isBlank()) smart.toCollection(linkedSetOf())
    else initialEndpoints.lineSequence().map(String::trim).filter { it in selectable }.toCollection(linkedSetOf())
    private val allowDeselectAll = selected.isNotEmpty()

    val chosen: Set<String> get() = selected

    fun setChecked(endpoint: String, checked: Boolean) {
        if (checked && endpoint in selectable) selected.add(endpoint)
        if (!checked) selected.remove(endpoint)
    }

    fun clear() = selected.clear()

    fun selectSmart() {
        selected.clear()
        selected.addAll(smart)
    }

    fun canConfirm(allowEmpty: Boolean): Boolean =
        selected.isNotEmpty() || allowEmpty && allowDeselectAll
}
