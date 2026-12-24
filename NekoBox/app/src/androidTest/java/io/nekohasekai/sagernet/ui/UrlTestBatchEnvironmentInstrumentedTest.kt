package io.nekohasekai.sagernet.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.bg.proto.UrlTestBuildEnvironment
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.ConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.ScopedDohBuildEnvironment
import io.nekohasekai.sagernet.fmt.scopedDoh
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UrlTestBatchEnvironmentInstrumentedTest {
    @Test fun batchReportsWarmResponseOnTheSameSocket() {
        val store = DataStore.configurationStore
        val oldTimeout = store.getString(Key.CONNECTION_TEST_TIMEOUT)
        val worker = Executors.newSingleThreadExecutor()
        try {
            DataStore.connectionTestTimeoutMs = 3500
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
                listener.soTimeout = 10_000
                val replies = worker.submit<Int> {
                    listener.accept().use { socket ->
                        socket.soTimeout = 3500
                        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val output = socket.getOutputStream()
                        repeat(2) { index ->
                            assertEquals("HEAD /generate_204 HTTP/1.1", input.readLine())
                            while (true) {
                                val header = checkNotNull(input.readLine())
                                if (header.isEmpty()) break
                            }
                            if (index == 0) Thread.sleep(600)
                            output.write("HTTP/1.1 204 No Content\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            output.flush()
                        }
                        2
                    }
                }
                val profile = ProxyEntity().apply {
                    putBean(ConfigBean().applyDefaultValues().apply {
                        name = "Warm URL test fixture"
                        config = """{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}"""
                    })
                }
                val test = UrlTest.forBatch("http://127.0.0.1:${listener.localPort}/generate_204")
                val ping = runBlocking { test.doTest(profile) }
                assertEquals(2, replies.get(5, TimeUnit.SECONDS).toInt())
                assertTrue("Expected warm RTT, got $ping ms including cold delay", ping in 1 until 500)
            }
        } finally {
            worker.shutdownNow()
            store.putString(Key.CONNECTION_TEST_TIMEOUT, oldTimeout)
        }
    }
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
