package io.nekohasekai.sagernet.bg.proto

import android.os.SystemClock
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.TcpEntryDnsConfig
import io.nekohasekai.sagernet.ipinfo.IpInfoStore
import io.nekohasekai.sagernet.group.GroupHostMapping
import java.net.InetSocketAddress
import java.net.Socket

internal class TcpLatencyTest(group: ProxyGroup, private val timeoutMs: Int) {
    private val dns = TcpEntryDnsConfig.load(group, AndroidConfigBuildEnvironment)
    private val requireNodeDns = group.requiresNodeDnsAdoption() && !dns.hasScopedPolicy

    class NameNotResolved : Exception()

    suspend fun doTest(bean: AbstractBean): Int {
        val original = GroupHostMapping.originalAddress(bean).orEmpty()
        val mapped = dns.dialTarget(original)
        // Legacy persisted mappings may still provide a literal TCP target. Never
        // resolve a mapped textual A through the physical network's system DNS.
        val host = mapped ?: bean.serverAddress.orEmpty()
        val port = bean.serverPort!!
        return withLatencyBudget(timeoutMs, SystemClock::elapsedRealtime) { budget ->
            val address = if (IpInfoStore.isIpLiteral(host)) host else {
                val scoped = dns.forHost(host, mapped = mapped != null)
                when {
                    scoped != null -> IpInfoStore.resolveScopedEntry(host, scoped, dns.resolverTag, budget.remainingMs())
                    dns.legacyResolvers.isNotEmpty() || !requireNodeDns ->
                        IpInfoStore.resolveEntry(host, dns.legacyResolvers, budget.remainingMs())
                    else -> null
                }
            } ?: run { budget.remainingMs(); throw NameNotResolved() }

            val literal = com.google.common.net.InetAddresses.forString(address.trim().removeSurrounding("[", "]"))
            val target = InetSocketAddress(literal, port) // never invoke hostname DNS inside the timed connect
            val socket = SagerNet.underlyingNetwork?.socketFactory?.createSocket() ?: Socket()
            return@withLatencyBudget tcpConnectLatency(socket, target, budget, SystemClock::elapsedRealtime)
        }
    }
}
