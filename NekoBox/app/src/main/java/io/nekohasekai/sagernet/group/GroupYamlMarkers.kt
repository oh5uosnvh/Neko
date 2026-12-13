package io.nekohasekai.sagernet.group

/** Only normalize the terminal MG marker; credentials are not URL-decoded YAML scalars. */
internal object GroupYamlMarkers {
    private val rawUserInfoMarker = Regex(
        """^(?:(vless|x365|trojan|fastup|ss)://)([^/?#@\s]+)#(x365|fastup|viewTurbo)@(?=(?:\[[^\[\]/?#@\s]+\]|[^:/?#@\s]+):[0-9]+(?:[/?#]|$))""",
        RegexOption.IGNORE_CASE,
    )

    // A literal hash in URI userinfo must escape before OkHttp interprets it as a fragment.
    fun escapeUserInfo(link: String): String {
        val match = rawUserInfoMarker.find(link) ?: return link
        val (scheme, userInfo, marker) = match.destructured
        val expected = when (scheme.lowercase()) {
            "vless", "x365" -> "x365"
            "trojan", "fastup" -> "fastup"
            else -> if (':' in userInfo) "viewTurbo" else return link
        }
        if (!marker.equals(expected, ignoreCase = true)) return link
        val hash = match.groups[3]!!.range.first - 1
        return link.replaceRange(hash, hash + 1, "%23")
    }

    fun x365(value: String?, explicit: Boolean = false) = normalize(value, "x365", explicit)
    fun viewTurbo(value: String?, explicit: Boolean = false) = normalize(value, "viewTurbo", explicit)
    fun fastup(value: String?, explicit: Boolean = false) = normalize(value, "fastup", explicit)

    private fun normalize(value: String?, suffix: String, explicit: Boolean): String? = when {
        value.isNullOrEmpty() -> value
        value.endsWith("#$suffix", true) -> value.dropLast(suffix.length + 1) + "#$suffix"
        value.endsWith("%23$suffix", true) -> value.dropLast(suffix.length + 3) + "#$suffix"
        explicit -> "$value#$suffix"
        else -> value
    }
}
