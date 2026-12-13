package io.nekohasekai.sagernet.group

/** Draft only, never persisted. Blank lines aren't credentials; don't trim a real password. */
internal class CredentialDraft private constructor(private val values: List<String>) {
    operator fun get(nodeIndex: Int): String = values[nodeIndex % values.size]

    companion object {
        fun parse(text: String, cycle: Boolean): CredentialDraft? {
            val lines = text.lines()
            if (!cycle && lines.size != 1 || lines.any { it.isBlank() }) return null
            return CredentialDraft(lines)
        }
    }
}

/** Recognize markers only on the protocol that owns them. Preserve casing and all trailing bytes. */
internal enum class CredentialSuffix(vararg markers: String) {
    VLESS("#x365"), SS("#vt", "#viewTurbo"), TROJAN("#fastup"), ANYTLS("#sl");

    private val prefixes = markers.asList()
    fun replace(old: String?, value: String): String {
        val at = old?.indexOfAny(prefixes, ignoreCase = true) ?: -1
        if (at < 0) return value
        // A pasted full credential must not duplicate or override this node's private suffix.
        val pasted = value.indexOfAny(prefixes, ignoreCase = true)
        return (if (pasted < 0) value else value.substring(0, pasted)) + old!!.substring(at)
    }
}
