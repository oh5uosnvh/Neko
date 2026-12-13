package io.nekohasekai.sagernet.group

import org.junit.Assert.*
import org.junit.Test

class NodeFileSidebandsTest {
    private fun hosts(text: String) = GroupYamlSidebands.stored(null, text)

    @Test fun nonConflictingHostsAccumulate() {
        val combined = hosts("a.example: 192.0.2.1").mergeForAppend(hosts("b.example: 192.0.2.2"))
        assertEquals(setOf("a.example", "b.example"), combined.hosts?.keys)
    }

    @Test fun cannotChangeAnExistingHostOrDnsEndpointList() {
        assertThrows(IllegalArgumentException::class.java) {
            hosts("a.example: 192.0.2.1").mergeForAppend(hosts("a.example: 192.0.2.2"))
        }
        val dns = "nameserver-policy: {example: [tls://first.example, tls://second.example]}"
        assertThrows(IllegalArgumentException::class.java) {
            GroupYamlSidebands.stored(dns, null).mergeForAppend(GroupYamlSidebands.stored(dns.replace("first", "last"), null))
        }
    }
}
