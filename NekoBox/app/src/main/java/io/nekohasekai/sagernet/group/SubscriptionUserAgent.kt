package io.nekohasekai.sagernet.group

internal object SubscriptionUserAgentPolicy {
    const val INHERIT_MASK = -1
    const val CLASH_VERGE_BIT = 1 shl 1
    const val NEKO_BOX_BIT = 1 shl 3
    const val ALL_PRESETS_MASK = CLASH_VERGE_BIT or NEKO_BOX_BIT

    data class Preset(val bit: Int, val label: String, val userAgent: String)

    // These bits are persisted in preferences, subscription records and backups.
    val presets = listOf(
        Preset(CLASH_VERGE_BIT, "clash-verge/v2.4.2", "clash-verge/v2.4.2"),
        // MatsuriDayo/NekoBoxForAndroid tag 1.4.2, commit 5768494d8ae3c74a057bb6d46c0f8dc071b0d821:
        // ktx/Nets.kt USER_AGENT + VERSION_NAME from nb4a.properties via Helpers.kt.
        Preset(NEKO_BOX_BIT, "NekoBox 1.4.2 官方 UA", "NekoBox/Android/1.4.2 (Prefer ClashMeta Format)"),
    )

    fun waves(
        groupMask: Int?, groupCustom: String?, globalMask: Int?, globalCustom: String?,
        defaultUserAgent: String,
    ): List<List<String>> {
        val explicitGroupMask = groupMask?.takeIf { it >= 0 }
        val custom = groupCustom?.trim()?.takeIf(String::isNotEmpty)
        // Older subscriptions have no group mask; their existing custom UA is an override.
        if (explicitGroupMask == null && custom != null) return listOf(listOf(custom))

        val mask = (explicitGroupMask ?: globalMask?.takeIf { it >= 0 } ?: ALL_PRESETS_MASK) and ALL_PRESETS_MASK
        if (mask == 0) {
            val effectiveCustom = if (explicitGroupMask != null) custom else globalCustom?.trim()?.takeIf(String::isNotEmpty)
            return listOf(listOf(effectiveCustom ?: defaultUserAgent))
        }
        return listOf(presets.filter { it.bit and mask != 0 }.map { it.userAgent })
    }
}
