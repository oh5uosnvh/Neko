package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts

/** The picker and detection are for groups with an actual local Clash/Mihomo source. */
internal object GroupDnsTargetPolicy {
    class Target(
        val group: ProxyGroup,
        val doh: String,
        val hosts: String,
        val detectedDoh: String = "",
        val hasClashSource: Boolean = false,
    )

    fun eligible(group: ProxyGroup): Boolean = group.type == GroupType.BASIC || group.type == GroupType.SUBSCRIPTION

    fun canPick(group: ProxyGroup, source: LocalGroupDnsSource?, nodeAddresses: () -> Collection<String>): Boolean {
        if (!eligible(group)) return false
        if (hasDns(group.dohOverride) || hasDns(group.manualNodeDns()) ||
            group.hostsOverride?.let(::hasHosts) == true) return true
        if (source == null) return false
        val addresses by lazy(nodeAddresses)
        return (group.dohOverride == null && source.matchingDnsPolicy { addresses }?.matchesPrivateNode == true) ||
            (group.hostsOverride == null && source.matchingHosts { addresses })
    }

    private fun hasDns(value: String?): Boolean = !value.isNullOrBlank() && runCatching {
        GroupDnsManagement.validateDoh(value)
        !GroupDnsPolicy.isYaml(value) || !GroupDnsPolicy.parse(value).isEmpty
    }.getOrDefault(false)

    fun hasHosts(hosts: String): Boolean = runCatching { GroupHosts.parseHosts(hosts).isNotEmpty() }.getOrDefault(false)
}
