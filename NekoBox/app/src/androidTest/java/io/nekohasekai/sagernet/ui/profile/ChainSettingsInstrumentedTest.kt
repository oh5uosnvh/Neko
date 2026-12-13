package io.nekohasekai.sagernet.ui.profile

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ChainSettingsInstrumentedTest {
    @Test fun unsavedChainUsesBothHopsAndKeepsTheSavedRelay() {
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val group = ProxyGroup(name = "chain-local-fixture")
        group.id = groups.createGroup(group)
        val loopback = InetAddress.getByName("127.0.0.1")
        val workers = Executors.newFixedThreadPool(2)
        try {
            ServerSocket(0, 4, loopback).use { front ->
                ServerSocket(0, 4, loopback).use { exit ->
                    // No external traffic. The synthetic exit answers the HTTP probe only after SOCKS negotiation.
                    front.soTimeout = 8000
                    exit.soTimeout = 8000
                    val first = workers.submit<Int> {
                        front.accept().use { incoming ->
                            incoming.soTimeout = 8000
                            val target = acceptSocks(incoming)
                            check(target == exit.localPort)
                            Socket(loopback, target).use { outbound ->
                                outbound.soTimeout = 8000
                                // Forward the second SOCKS greeting, CONNECT and HTTP request independently.
                                val input = DataInputStream(incoming.getInputStream())
                                val output = incoming.getOutputStream()
                                val upstream = DataInputStream(outbound.getInputStream())
                                val sink = outbound.getOutputStream()
                                val greeting = ByteArray(2).also(input::readFully)
                                sink.write(greeting)
                                sink.write(ByteArray(greeting[1].toInt() and 255).also(input::readFully))
                                sink.flush()
                                output.write(ByteArray(2).also(upstream::readFully)); output.flush()
                                val head = ByteArray(4).also(input::readFully)
                                sink.write(head); sink.write(socksAddress(input, head[3].toInt() and 255)); sink.flush()
                                output.write(ByteArray(10).also(upstream::readFully)); output.flush()
                                repeat(2) {
                                    sink.write(httpHeader(input).toByteArray(Charsets.US_ASCII)); sink.flush()
                                    output.write(httpHeader(upstream).toByteArray(Charsets.US_ASCII)); output.flush()
                                }
                            }
                            target
                        }
                    }
                    val last = workers.submit<Int> {
                        exit.accept().use { socket ->
                            socket.soTimeout = 8000
                            val target = acceptSocks(socket)
                            repeat(2) {
                                check(httpHeader(socket.getInputStream()).lineSequence().first().contains(" /draft-probe "))
                                socket.getOutputStream().write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray())
                                socket.getOutputStream().flush()
                            }
                            target
                        }
                    }
                    fun hop(name: String, port: Int) = ProxyEntity(groupId = group.id).putBean(SOCKSBean().apply {
                        this.name = name
                        serverAddress = "127.0.0.1"
                        serverPort = port
                        initializeDefaultValues()
                    })
                    val ids = profiles.insertAndGetIds(listOf(hop("Front", front.localPort), hop("Unusable relay", 9), hop("Exit", exit.localPort)))
                    val chainId = profiles.insertAndGetIds(listOf(ProxyEntity(groupId = group.id).putBean(ChainBean().apply {
                        name = "Draft chain"
                        proxies = ids.toMutableList()
                        initializeDefaultValues()
                    }))).single()
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                    val intent = Intent(context, ChainSettingsActivity::class.java)
                        .putExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, chainId)
                    ActivityScenario.launch<ChainSettingsActivity>(intent).use { scenario ->
                        lateinit var host: ChainSettingsActivity
                        await(scenario) {
                            host = it
                            it.findViewById<RecyclerView>(R.id.configuration_list).findViewHolderForAdapterPosition(1) != null
                        }
                        scenario.onActivity { activity ->
                            val list = activity.findViewById<RecyclerView>(R.id.configuration_list)
                            val row = requireNotNull(list.findViewHolderForAdapterPosition(1)).itemView
                            val name = row.findViewById<TextView>(R.id.chain_hop_name)
                            val pencil = row.findViewById<View>(R.id.chain_hop_edit)
                            val remove = row.findViewById<View>(R.id.chain_hop_remove)
                            val locations = List(3) { IntArray(2) }
                            listOf<View>(name, pencil, remove).forEachIndexed { index, view -> view.getLocationInWindow(locations[index]) }
                            assertTrue(locations[0][0] + name.width <= locations[1][0])
                            assertTrue(locations[1][0] < locations[2][0])
                            val addWidth = activity.findViewById<View>(R.id.chain_add_server).width
                            val testWidth = activity.findViewById<View>(R.id.chain_test_exit).width
                            assertTrue(kotlin.math.abs(addWidth - testWidth) <= 1)
                            assertTrue(remove.performClick())
                        }
                        await(scenario) {
                            val list = it.findViewById<RecyclerView>(R.id.configuration_list)
                            val row = list.findViewHolderForAdapterPosition(1)?.itemView
                            list.adapter?.itemCount == 2 && row != null &&
                                row.findViewById<TextView>(R.id.chain_hop_name)?.text == "Exit" &&
                                row.findViewById<View>(R.id.chain_hop_empty)?.isShown == false
                        }
                        val elapsed = runBlocking { host.testDraftExitLatency("http://127.0.0.1:18765/draft-probe", 5000) }
                        assertTrue(elapsed >= 0)
                        assertEquals(exit.localPort, first.get(2, TimeUnit.SECONDS).toInt())
                        assertEquals(18765, last.get(2, TimeUnit.SECONDS).toInt())
                        assertEquals(ids, profiles.getById(chainId)?.chainBean?.proxies)
                        assertNotNull(profiles.getById(ids[1]))
                    }
                }
            }
        } finally {
            workers.shutdownNow()
            profiles.deleteByGroup(group.id)
            groups.deleteGroup(group)
        }
    }

    @Test fun nestedChainUsesAllThreeHopsDespiteCustomTagAndDetour() {
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val group = ProxyGroup(name = "chain-nested-fixture")
        group.id = groups.createGroup(group)
        val loopback = InetAddress.getByName("127.0.0.1")
        val workers = Executors.newFixedThreadPool(8)
        try {
            ServerSocket(0, 1, loopback).use { front ->
                ServerSocket(0, 1, loopback).use { relay ->
                    ServerSocket(0, 1, loopback).use { exit ->
                        listOf(front, relay, exit).forEach { it.soTimeout = 8000 }
                        fun forward(server: ServerSocket, next: ServerSocket) = workers.submit {
                            server.accept().use { incoming ->
                                incoming.soTimeout = 8000
                                check(acceptSocks(incoming) == next.localPort)
                                Socket(loopback, next.localPort).use { upstream ->
                                    upstream.soTimeout = 8000
                                    val upload = workers.submit {
                                        incoming.getInputStream().copyTo(upstream.getOutputStream())
                                    }
                                    try {
                                        upstream.getInputStream().copyTo(incoming.getOutputStream())
                                    } finally {
                                        upload.cancel(true)
                                    }
                                }
                            }
                        }
                        val first = forward(front, relay)
                        val middle = forward(relay, exit)
                        val last = workers.submit {
                            exit.accept().use { socket ->
                                socket.soTimeout = 8000
                                check(acceptSocks(socket) == 18765)
                                repeat(2) {
                                    check(httpHeader(socket.getInputStream()).startsWith("GET /nested-probe "))
                                    socket.getOutputStream().write("HTTP/1.1 204 No Content\r\n\r\n".toByteArray())
                                    socket.getOutputStream().flush()
                                }
                            }
                        }
                        fun hop(name: String, server: ServerSocket) = ProxyEntity(groupId = group.id).putBean(SOCKSBean().apply {
                            this.name = name
                            serverAddress = "127.0.0.1"
                            serverPort = server.localPort
                            initializeDefaultValues()
                            if (server == relay) customOutboundJson = """{"tag":"wrong-relay","detour":"missing-outbound"}"""
                        })
                        fun chain(name: String, ids: List<Long>) = ProxyEntity(groupId = group.id).putBean(ChainBean().apply {
                            this.name = name
                            proxies = ids.toMutableList()
                            initializeDefaultValues()
                        })
                        val ids = profiles.insertAndGetIds(listOf(hop("Front", front), hop("Relay", relay), hop("Exit", exit)))
                        val inner = profiles.insertAndGetIds(listOf(chain("Inner", ids.take(2)))).single()
                        val outer = chain("Outer", listOf(inner, ids.last()))
                        assertTrue(runBlocking { UrlTest("http://127.0.0.1:18765/nested-probe", 5000).doTest(outer) } >= 0)
                        listOf(last, middle, first).forEach { it.get(3, TimeUnit.SECONDS) }
                    }
                }
            }
        } finally {
            workers.shutdownNow()
            profiles.deleteByGroup(group.id)
            groups.deleteGroup(group)
        }
    }

    private fun await(scenario: ActivityScenario<ChainSettingsActivity>, test: (ChainSettingsActivity) -> Boolean) {
        val end = SystemClock.uptimeMillis() + 4000
        while (SystemClock.uptimeMillis() < end) {
            var ready = false
            scenario.onActivity { ready = test(it) }
            if (ready) return
            SystemClock.sleep(25)
        }
        error("Chain row never became visible")
    }

    private fun acceptSocks(socket: Socket): Int {
        val input = DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        check(input.readUnsignedByte() == 5)
        val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
        check(0.toByte() in methods)
        out.write(byteArrayOf(5, 0)); out.flush()
        check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 1 && input.readUnsignedByte() == 0)
        val address = socksAddress(input, input.readUnsignedByte())
        out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); out.flush()
        return ((address[address.size - 2].toInt() and 255) shl 8) or (address.last().toInt() and 255)
    }

    private fun socksAddress(input: DataInputStream, type: Int): ByteArray = when (type) {
        1 -> ByteArray(6).also(input::readFully)
        4 -> ByteArray(18).also(input::readFully)
        3 -> input.readUnsignedByte().let { size -> byteArrayOf(size.toByte()) + ByteArray(size + 2).also(input::readFully) }
        else -> error("Unexpected SOCKS address type")
    }

    private fun httpHeader(input: java.io.InputStream): String = buildString {
        repeat(8192) {
            val next = input.read()
            check(next >= 0)
            append(next.toChar())
            if (length >= 4 && this[length - 4] == '\r' && this[length - 3] == '\n' &&
                this[length - 2] == '\r' && this[length - 1] == '\n') return@buildString
        }
        error("Invalid local HTTP header")
    }
}
