package io.nekohasekai.sagernet.bg.proto

import android.os.Trace
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.ConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.ScopedDohBuildEnvironment
import io.nekohasekai.sagernet.fmt.scopedDoh
import io.nekohasekai.sagernet.group.GroupDnsPolicy

/** Group inputs are fixed on first use for one batch, including groups reached through a chain. */
internal class UrlTestBuildEnvironment(
    private val source: ConfigBuildEnvironment = AndroidConfigBuildEnvironment,
) : ConfigBuildEnvironment by source, ScopedDohBuildEnvironment {
    // Never cache profiles, beans, serialized YAML files or a built config/box. Builders
    // mutate beans, and the next worker must still load and validate its own profile row.
    private val groups = HashMap<Long, ProxyGroup?>()
    private val hosts = HashMap<Long, Map<String, List<String>>>()
    private val doh = HashMap<Long, GroupDnsPolicy>()
    private val dns = HashMap<Long, List<String>>()

    override fun group(id: Long): ProxyGroup? = synchronized(groups) {
        if (id !in groups) groups[id] = source.group(id)
        groups[id]
    }

    override fun groupHosts(group: ProxyGroup): Map<String, List<String>> = synchronized(hosts) {
        hosts.getOrPut(group.id) { trace("NekoPro.latency.groupHosts") { source.groupHosts(group) } }
    }

    override fun resolvedScopedDoh(group: ProxyGroup): GroupDnsPolicy = synchronized(doh) {
        doh.getOrPut(group.id) { trace("NekoPro.latency.groupDoH") { source.scopedDoh(group) } }
    }

    override fun groupNodeDns(group: ProxyGroup): List<String> = synchronized(dns) {
        dns.getOrPut(group.id) { source.groupNodeDns(group) }
    }

    private inline fun <T> trace(section: String, block: () -> T): T {
        Trace.beginSection(section)
        return try { block() } finally { Trace.endSection() }
    }
}
