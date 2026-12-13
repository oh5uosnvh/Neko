package io.nekohasekai.sagernet.database

/** Historical identity only. These names are the directory names in both shipped locales. */
internal object RetiredRouteCatalog {
    val folders = listOf("Google", "Twitter", "Facebook", "Instagram", "TikTok", "Telegram",
        "YouTube", "Netflix", "OpenAI", "Claude", "Gemini", "Apple", "Microsoft", "Emby")
        .associateBy { "remote_${it.lowercase()}" }

    fun originalUrl(folder: String) =
        "https://fastly.jsdelivr.net/gh/blackmatrix7/ios_rule_script@master/rule/Clash/$folder/$folder.yaml"

    // Also applied to old backup imports. A user edit to any non-cache field (except list
    // position, which changes when neighbours move) makes this an independently kept rule.
    fun owns(rule: RuleEntity): Boolean = with(rule) {
        (folders[builtinKey] == name && sourceUrl == originalUrl(name)) && enabled && outbound == 0L &&
            config.isEmpty() && packages.isEmpty() && port.isEmpty() && sourcePort.isEmpty() &&
            network.isEmpty() && source.isEmpty() && protocol.isEmpty() && legacyRuleSets.isEmpty() &&
            (cachedRuleCount > 0 || (domains.isEmpty() && ip.isEmpty()))
    }
}
