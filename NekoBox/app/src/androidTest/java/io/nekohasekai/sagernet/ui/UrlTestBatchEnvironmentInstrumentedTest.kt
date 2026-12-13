package io.nekohasekai.sagernet.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.bg.proto.UrlTestBuildEnvironment
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.ConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.ScopedDohBuildEnvironment
import io.nekohasekai.sagernet.fmt.scopedDoh
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UrlTestBatchEnvironmentInstrumentedTest {
    @Test fun resolvesGroupSettingsOncePerBatchAndRefreshesThemForTheNextBatch() {
        val group = ProxyGroup(id = 1)
        var address = "192.0.2.1"
        var groupReads = 0
        var hostsReads = 0
        var dnsReads = 0
        var scopedReads = 0
        val source = object : ConfigBuildEnvironment, ScopedDohBuildEnvironment {
            override fun group(id: Long): ProxyGroup { groupReads++; return group }
            override fun groupHosts(group: ProxyGroup): Map<String, List<String>> {
                hostsReads++
                return mapOf("proxy.example" to listOf(address))
            }
            override fun groupNodeDns(group: ProxyGroup): List<String> { dnsReads++; return listOf(address) }
            override fun resolvedScopedDoh(group: ProxyGroup): GroupDnsPolicy { scopedReads++; return GroupDnsPolicy.Empty }
        }
        val batch = UrlTestBuildEnvironment(source)
        repeat(109) {
            val row = checkNotNull(batch.group(1))
            assertEquals(listOf("192.0.2.1"), batch.groupHosts(row)["proxy.example"])
            assertEquals(listOf("192.0.2.1"), batch.groupNodeDns(row))
            assertEquals(GroupDnsPolicy.Empty, batch.scopedDoh(row))
        }
        assertEquals(listOf(1, 1, 1, 1), listOf(groupReads, hostsReads, dnsReads, scopedReads))
        address = "192.0.2.2"
        val next = UrlTestBuildEnvironment(source)
        val row = checkNotNull(next.group(1))
        assertEquals(listOf(address), next.groupHosts(row)["proxy.example"])
        assertEquals(listOf(address), next.groupNodeDns(row))
        next.scopedDoh(row)
        assertEquals(listOf(2, 2, 2, 2), listOf(groupReads, hostsReads, dnsReads, scopedReads))
    }
}
