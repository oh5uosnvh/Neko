package io.nekohasekai.sagernet.group

import android.app.Notification
import android.app.NotificationManager
import android.net.VpnService
import android.os.Build
import android.widget.FrameLayout
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.ui.ConfigurationFragment
import io.nekohasekai.sagernet.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Disposable API 35 emulator. Both YAML nodes terminate CONNECT locally. The TEST-NET
 * destination has no HTTP server; a successful marker can only come from the selected node. */
@RunWith(AndroidJUnit4::class)
class AppRouteTrafficInstrumentedTest {
    private class ReplyGate(private val replyAfterRelease: Boolean = true) : Closeable {
        private val requests = AtomicInteger()
        val arrived = CountDownLatch(1)
        private val release = CountDownLatch(1)
        fun waitForRelease(hasWarmup: Boolean): Boolean {
            // Only the control probe has a warm-up; hold the single batch HEAD immediately.
            if (hasWarmup && requests.incrementAndGet() == 1) return true
            arrived.countDown()
            return release.await(55, TimeUnit.SECONDS) && replyAfterRelease
        }
        override fun close() = release.countDown()
    }

    private class Node(val marker: String, val path: String = "/latency/${UUID.randomUUID()}") : Closeable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port get() = listener.localPort
        val latencyPort = 18082
        @Volatile var gate: ReplyGate? = null
        @Volatile var stallTestResponse = false
        val stalledTests = AtomicInteger()
        val testUrl get() = "http://203.0.113.7:$latencyPort$path"
        val replies = AtomicInteger()
        val accepted = AtomicInteger()
        val appConnects = AtomicInteger()
        val rejectedApp = AtomicInteger()
        val rejectedTest = AtomicInteger()
        @Volatile private var online = true
        private val active = ConcurrentHashMap.newKeySet<Socket>()
        private val handlers = Executors.newFixedThreadPool(6)

        // Keep the same listener, profile and proxy port throughout the outage.
        fun cut() { online = false; active.forEach { it.close() } }
        fun restore() { online = true }

        private val worker = thread(isDaemon = true) {
            while (!listener.isClosed) {
                val socket = try { listener.accept() } catch (_: IOException) { break }
                accepted.incrementAndGet()
                active.add(socket)
                handlers.execute {
                    try { socket.use { serve(it) } }
                    catch (_: IOException) { /* cut, peer close, or timeout */ }
                    finally { active.remove(socket) }
                }
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 3500
            val reader = socket.getInputStream().bufferedReader()
            val out = socket.getOutputStream()
            val request = reader.readLine() ?: return
            if (!request.startsWith("CONNECT 203.0.113.7:")) return
            val target = request.substringAfter("CONNECT ").substringBefore(' ')
            if (target == "203.0.113.7:18080") appConnects.incrementAndGet()
            while (!reader.readLine().isNullOrEmpty()) Unit
            if (!online) {
                when (target) {
                    "203.0.113.7:18080" -> rejectedApp.incrementAndGet()
                    "203.0.113.7:$latencyPort" -> rejectedTest.incrementAndGet()
                }
                out.write("HTTP/1.1 503 Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return
            }
            out.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            when (val message = reader.readLine()) {
                "probe" -> out.write("$marker\n".toByteArray())
                "stream" -> if (target == "203.0.113.7:18080") {
                    socket.soTimeout = 60_000
                    while (true) {
                        val sequence = reader.readLine() ?: break
                        out.write("$marker $sequence\n".toByteArray())
                    }
                }
                "hold" -> {
                    out.write("$marker live\n".toByteArray())
                    if (reader.readLine() == "still live?") out.write("$marker live\n".toByteArray())
                }
                "GET $path HTTP/1.1", "HEAD $path HTTP/1.1" -> if (target == "203.0.113.7:$latencyPort") {
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    if (stallTestResponse) {
                        stalledTests.incrementAndGet()
                        reader.readLine() // Send no response; wait for cancellation or the fixture socket timeout.
                        return
                    }
                    if (gate?.waitForRelease(hasWarmup = message == "GET $path HTTP/1.1") == false) return
                    // Force a fresh tunnel for each request, including both control GETs.
                    out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                    replies.incrementAndGet()
                }
            }
        }

        override fun close() {
            listener.close()
            worker.join(4000)
            gate?.close()
            active.forEach { it.close() }
            handlers.shutdown()
            check(handlers.awaitTermination(4, TimeUnit.SECONDS)) { "Fixture handlers still active" }
        }
    }

    private fun awaitMarker(port: Int, expected: String) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        var observed = "no connection"
        do {
            observed = runCatching { Socket().use {
                it.connect(InetSocketAddress("203.0.113.7", port), 900)
                it.soTimeout = 1300
                it.getOutputStream().write("probe\n".toByteArray())
                it.getInputStream().bufferedReader().readLine() ?: "EOF"
            } }.getOrElse { it.javaClass.simpleName }
            if (observed == expected) return
            SystemClock.sleep(250)
        } while (SystemClock.elapsedRealtime() < deadline)
        assertEquals("Fresh TCP connection to port $port", expected, observed)
    }

    private fun await(description: String, condition: (remainingMs: Long) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 25000
        var remaining = end - SystemClock.elapsedRealtime()
        while (remaining > 0) {
            if (condition(remaining)) return
            SystemClock.sleep((end - SystemClock.elapsedRealtime()).coerceIn(0L, 100L))
            remaining = end - SystemClock.elapsedRealtime()
        }
        fail(description)
    }

    // A control or batch spinner can keep the main queue from becoming idle. Post directly
    // so the instrumentation thread waits only for this action, even while a GET is held.
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun <T> onUi(description: String, remainingMs: Long = 5_000, action: () -> T): T {
        val task = FutureTask<T> { action() }
        assertTrue(mainHandler.post(task))
        try {
            return task.get(minOf(5_000L, remainingMs), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw AssertionError("Timed out on main thread: $description", e)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            task.cancel(false) // Do not run a queued click after the test has timed out.
        }
    }

    private fun awaitControl(activity: MainActivity, expectSuccess: Boolean, evidence: () -> Boolean) {
        await("Control bar: missing fresh ${if (expectSuccess) "success" else "failure"} on selected proxy") { remaining ->
            val displayed = onUi("read control bar", remaining) {
                val delay = activity.findViewById<TextView>(R.id.vpn_bar_delay)
                val text = delay.text.toString()
                val ms = Regex("[0-9]+").find(text)?.value
                delay.isShown && if (expectSuccess) {
                    ms != null && text == activity.getString(R.string.vpn_bar_latency, ms)
                } else text == activity.getString(R.string.unavailable) // fixture rejects HTTP CONNECT with 503
            }
            displayed && evidence()
        }
    }

    private fun clickControl(activity: MainActivity) = onUi("click control bar") {
        val readouts = activity.findViewById<View>(R.id.vpn_bar_readouts)
        assertTrue("VPN readouts must be visible and enabled", readouts.isShown && readouts.isClickable)
        assertTrue(readouts.performClick())
    }

    private fun checkSameNode(id: Long, activity: MainActivity) {
        assertEquals("User selection", id, DataStore.selectedProxy)
        assertEquals("Active profile", id, DataStore.currentProfile)
        onUi("check VPN") { assertTrue("VPN must be established", activity.connection.service?.isVpnEstablished == true) }
    }

    private fun importNodes(group: Long, vararg exits: Node): List<Long> {
        val yaml = exits.joinToString("\n", prefix = "proxies:\n") {
            "  - {name: ${it.marker}, type: http, server: 127.0.0.1, port: ${it.port}}"
        }
        return runBlocking { requireNotNull(RawUpdater.parseRaw(yaml)) }.mapIndexed { i, bean ->
            SagerDatabase.proxyDao.addProxy(ProxyEntity(groupId = group, userOrder = i + 1L).putBean(bean))
        }
    }

    private fun withRunningVpn(test: (MainActivity) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Capture once before starting the VPN and its automatic control-bar animation.
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            SagerNet.startService()
            try { test(activity) } finally {
                SagerNet.stopService()
                // stopService is a broadcast; do not delete the profile while teardown still uses it.
                await("VPN teardown did not finish") { DataStore.serviceState == BaseService.State.Stopped }
            }
        }
    }

    @Test fun yamlNodesManualPortAndApplicationRulesChooseActualExit() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val rules = SagerDatabase.rulesDao
        Node("A").use { a -> Node("B").use { b ->
            withVpnFixture(a) { group, created ->
                val nodes = importNodes(group, a, b)
                assertEquals(2, nodes.size)
                DataStore.selectedProxy = nodes.first()
                created += rules.createRule(RuleEntity(name = "Manual port", port = "18081", outbound = nodes.last(), enabled = true))
                withRunningVpn {
                    awaitMarker(18080, "A")
                    awaitMarker(18081, "B")
                    val appRule = RuleEntity(name = "This client", packages = setOf(ctx.packageName), outbound = nodes.last(), enabled = true, userOrder = -1)
                    created += rules.createRule(appRule)
                    SagerNet.reloadService()
                    awaitMarker(18080, "B")
                    rules.updateEnabled(created.last(), false)
                    SagerNet.reloadService()
                    awaitMarker(18080, "A")
                }
            }
        } }
    }

    @Test fun rebuildClosesPreviousVpnBeforeConnectingAgain() {
        Node("restart").use { node -> withVpnFixture(node) { group, _ ->
            DataStore.selectedProxy = importNodes(group, node).single()
            withRunningVpn { activity ->
                awaitMarker(18080, node.marker)
                val service = onUi("obtain live binder") { checkNotNull(activity.connection.service) }
                val events = java.util.concurrent.LinkedBlockingQueue<Pair<BaseService.State, Long>>()
                val observer = object : io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback.Stub() {
                    override fun stateChanged(state: Int, profileName: String?, msg: String?) {
                        events.add(BaseService.State.entries[state] to SystemClock.elapsedRealtime())
                    }
                    override fun missingPlugin(profileName: String?, pluginName: String?) = Unit
                    override fun cbSpeedUpdate(stats: io.nekohasekai.sagernet.aidl.SpeedDisplayData) = Unit
                    override fun cbTrafficUpdate(stats: io.nekohasekai.sagernet.aidl.TrafficData) = Unit
                    override fun cbTrafficBatch(stats: List<io.nekohasekai.sagernet.aidl.TrafficData>) = Unit
                    override fun cbSelectorUpdate(id: Long) = Unit
                }
                fun expect(state: BaseService.State): Long {
                    val next = events.poll(15, TimeUnit.SECONDS)
                    assertEquals("Unexpected service transition", state, next?.first)
                    return requireNotNull(next).second
                }
                val networks = activity.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                fun activeVpn() = networks.activeNetwork?.takeIf { network ->
                    networks.getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
                }
                await("Android did not expose the initial VPN network") { activeVpn() != null }
                val originalNetwork = checkNotNull(activeVpn())
                service.registerCallback(observer, 0)
                try {
                    val before = service.serviceGeneration
                    SagerNet.reloadService()
                    expect(BaseService.State.Stopping)
                    expect(BaseService.State.Stopped)
                    expect(BaseService.State.Connecting)
                    expect(BaseService.State.Connected)
                    assertTrue(service.isVpnEstablished)
                    assertNotEquals(before, service.serviceGeneration)
                    await("Android still routes traffic on the original VPN network") {
                        activeVpn()?.let { it != originalNetwork } == true
                    }
                    awaitMarker(18080, node.marker)

                } finally { service.unregisterCallback(observer) }
            }
        } }
    }

    @Test fun switchingRouteModeWhileConnectedRebuildsVpnAndChangesTraffic() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS,
        )
        Node("default").use { a -> Node("smart").use { b ->
            withVpnFixture(a) { group, created ->
                val nodes = importNodes(group, a, b)
                DataStore.selectedProxy = nodes.first()
                val rules = SagerDatabase.rulesDao
                created += rules.createRule(RuleEntity(domains = "geosite:cn", outbound = -1, enabled = true))
                created += rules.createRule(RuleEntity(ip = "geoip:cn", outbound = -1, enabled = true))
                created += rules.createRule(RuleEntity(port = "18081", outbound = nodes.last(), enabled = true))
                withRunningVpn { activity ->
                    awaitMarker(18080, a.marker)
                    awaitMarker(18081, b.marker)

                    val notifications = requireNotNull(activity.getSystemService(NotificationManager::class.java))
                    fun awaitModeLabel(currentMode: Int, click: Boolean = false) {
                        val label = activity.getString(if (currentMode == 1) R.string.notification_route_global
                            else R.string.notification_route_smart)
                        await("VPN notification did not expose all four actions with current mode $label") {
                            val notice = notifications.activeNotifications.firstOrNull { it.id == 1 }?.notification
                                ?: return@await false
                            onUi("inflate expanded VPN notification") {
                                val remote = Notification.Builder.recoverBuilder(activity, notice).createBigContentView()
                                    ?: return@onUi false
                                val view = remote.apply(activity, FrameLayout(activity))
                                listOf(R.id.vpn_notification_stop, R.id.vpn_notification_switch, R.id.vpn_notification_reset)
                                    .forEach { assertTrue(requireNotNull(view.findViewById<View>(it)).hasOnClickListeners()) }
                                val button = requireNotNull(view.findViewById<TextView>(R.id.vpn_notification_route))
                                button.text.toString() == label && (!click || button.performClick())
                            }
                        }
                    }

                    fun rebuildTo(mode: Int, expectedDefault: String, expectedRule: String) {
                        val oldGeneration = serviceGeneration(activity)
                        awaitModeLabel(1 - mode, click = true)
                        await("route-mode reload did not establish a new VPN service") {
                            DataStore.serviceState == BaseService.State.Connected &&
                                activity.connection.service?.isVpnEstablished == true &&
                                serviceGeneration(activity) != oldGeneration
                        }
                        assertEquals(mode, DataStore.routeMode)
                        awaitMarker(18080, expectedDefault)
                        awaitMarker(18081, expectedRule)
                        awaitModeLabel(mode)
                    }

                    rebuildTo(1, a.marker, a.marker)
                    rebuildTo(0, a.marker, b.marker)
                }
            }
        } }
    }

    @Test fun globalTrafficFollowsSelectedNodeThroughSelector() = switchGlobalNode(selector = true)
    @Test fun globalTrafficFollowsSelectedNodeThroughFullRebuild() = switchGlobalNode(selector = false)

    private fun switchGlobalNode(selector: Boolean) {
        Node("A").use { a -> Node("B", a.path).use { b -> withVpnFixture(a) { group, _ ->
            SagerDatabase.groupDao.updateGroup(requireNotNull(SagerDatabase.groupDao.getById(group)).apply {
                isSelector = selector
            })
            val (first, second) = importNodes(group, a, b)
            DataStore.routeMode = 1
            DataStore.selectedProxy = first
            withRunningVpn { activity ->
                awaitMarker(18080, "A")
                var generation = serviceGeneration(activity)
                DataStore.selectedProxy = second
                SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.SelectorOnly(second))
                awaitMarker(18080, "B")
                val switchedToB = serviceGeneration(activity)
                if (selector) assertEquals("selector switch must stay in the same VPN service", generation, switchedToB)
                else assertNotEquals("disabled selector must rebuild the VPN", generation, switchedToB)
                generation = switchedToB
                DataStore.selectedProxy = first
                SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.SelectorOnly(first))
                awaitMarker(18080, "A")
                val switchedToA = serviceGeneration(activity)
                if (selector) assertEquals("selector switch must stay in the same VPN service", generation, switchedToA)
                else assertNotEquals("disabled selector must rebuild the VPN", generation, switchedToA)
            }
        } } }
    }

    @Test fun firstAutomaticUrlTestAfterVpnStartsWithoutManualTap() {
        Node("cold-start").use { node -> withVpnFixture(node) { group, _ ->
            val id = importNodes(group, node).single()
            DataStore.selectedProxy = id
            val store = DataStore.configurationStore
            val saved = store.getString(Key.CONNECTION_TEST_TIMEOUT)
            try {
                DataStore.connectionTestTimeoutMs = 3500
                repeat(3) {
                    val before = node.replies.get()
                    withRunningVpn { activity ->
                        awaitControl(activity, true) { node.replies.get() == before + 2 }
                        checkSameNode(id, activity)
                    }
                }
            } finally {
                store.putString(Key.CONNECTION_TEST_TIMEOUT, saved)
            }
        } }
    }

    @Test fun firstAutomaticUrlTestAfterSelectorSwitch() = switchAutomatic(selector = true)
    @Test fun firstAutomaticUrlTestAfterFullRebuild() = switchAutomatic(selector = false)

    private fun switchAutomatic(selector: Boolean) {
        Node("A").use { a -> Node("B", a.path).use { b -> withVpnFixture(a) { group, _ ->
            val groups = SagerDatabase.groupDao
            groups.updateGroup(requireNotNull(groups.getById(group)).apply { isSelector = selector })
            val (first, second) = importNodes(group, a, b)
            DataStore.selectedProxy = first
            withRunningVpn { activity ->
                awaitControl(activity, true) { a.replies.get() == 2 }
                val oldSession = controlSession(activity)
                fun switch(id: Long) {
                    DataStore.selectedProxy = id // same order and reload reason as a node-card tap
                    SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.SelectorOnly(id))
                }
                // A failed first probe must not be hidden by an automatic retry, nor may the
                // old A readout satisfy the assertion while B's measured GET is outstanding.
                val store = DataStore.configurationStore
                val savedTimeout = store.getString(Key.CONNECTION_TEST_TIMEOUT)
                try {
                    // The service reads its budget when it creates B's probe. Allow time for the UI sample.
                    DataStore.connectionTestTimeoutMs = 60_000
                    ReplyGate().use { held ->
                        b.gate = held
                        switch(second)
                        assertTrue("B never received its first measured GET", held.arrived.await(15, TimeUnit.SECONDS))
                        onUi("sample held B probe") {
                            val delay = activity.findViewById<TextView>(R.id.vpn_bar_delay)
                            val indicator = activity.findViewById<View>(R.id.vpn_bar_delay_indicator)
                            assertEquals("Only B's warm-up may have replied", 1, b.replies.get())
                            val text = delay.text.toString()
                            assertEquals("Retired latency text during B's probe (shown=${delay.isShown})",
                                delay.context.getString(R.string.vpn_bar_latency, "--"), text)
                            assertTrue("B must still be checking (text=$text)", indicator.isShown && !delay.isShown)
                        }
                    }
                } finally {
                    store.putString(Key.CONNECTION_TEST_TIMEOUT, savedTimeout)
                }
                awaitControl(activity, true) { b.replies.get() == 2 }
                checkSameNode(second, activity)
                val secondSession = controlSession(activity)
                assertNotEquals(oldSession, secondSession)
                assertEquals(2, a.replies.get())
                a.cut(); switch(first)
                awaitControl(activity, false) { a.rejectedTest.get() > 0 }
                checkSameNode(first, activity)
                assertNotEquals(oldSession, controlSession(activity))
                assertEquals(2, b.replies.get())
            }
        } } }
    }

    private fun controlSession(activity: MainActivity): Long {
        val session = onUi("read control session") { checkNotNull(activity.connection.service).controlProbeSession }
        assertTrue(session > 0L)
        return session
    }

    private fun serviceGeneration(activity: MainActivity): Long =
        onUi("read service generation") { checkNotNull(activity.connection.service).serviceGeneration }

    @Test fun currentNodeRecoversFreshAppTrafficAndControlBarUrlTest() {
        Node("A-${UUID.randomUUID()}").use { a -> withVpnFixture(a) { group, _ ->
            val id = importNodes(group, a).single()
            DataStore.selectedProxy = id // the only selection, before starting the VPN
            withRunningVpn { activity ->
                awaitMarker(18080, a.marker)
                // Drain MainActivity's automatic on-connect URLTest before the manual clicks.
                awaitControl(activity, true) { a.replies.get() > 0 }
                checkSameNode(id, activity)

                Socket().use { socket ->
                    socket.connect(InetSocketAddress("203.0.113.7", 18080), 2000)
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    val out = socket.getOutputStream()
                    out.write("hold\n".toByteArray())
                    assertEquals("${a.marker} live", reader.readLine())
                    a.cut()
                    val result = try {
                        out.write("still live?\n".toByteArray())
                        reader.readLine()
                    } catch (_: IOException) { null }
                    assertNull("The established stream must no longer deliver data", result)
                }
                val duringFault = try { Socket().use { socket ->
                    socket.connect(InetSocketAddress("203.0.113.7", 18080), 2000)
                    socket.soTimeout = 2000
                    socket.getOutputStream().write("probe\n".toByteArray())
                    socket.getInputStream().bufferedReader().readLine()
                } } catch (_: IOException) { null }
                assertNull("A new app request cannot succeed during the outage", duringFault)
                await("No failed app CONNECT at the selected node") { a.rejectedApp.get() > 0 }
                clickControl(activity)
                awaitControl(activity, false) { a.rejectedTest.get() > 0 }
                checkSameNode(id, activity)

                a.restore() // same listener; no reload, new selection, direct fallback, or service start
                awaitMarker(18080, a.marker)
                val beforeClick = a.replies.get()
                clickControl(activity)
                awaitControl(activity, true) { a.replies.get() > beforeClick }
                checkSameNode(id, activity)
            }
        } }
    }

    @Test fun controlProbeRecoversOnFirstRetryAfterSilentTimeoutWithoutRestart() {
        Node("silent").use { node -> withVpnFixture(node) { group, _ ->
            val id = importNodes(group, node).single()
            val oldTimeout = DataStore.connectionTestTimeoutMs
            try {
                DataStore.connectionTestTimeoutMs = 2250
                DataStore.selectedProxy = id
                withRunningVpn { activity ->
                    awaitMarker(18080, node.marker)
                    awaitControl(activity, true) { node.replies.get() > 0 }
                    val service = onUi("obtain live binder") { checkNotNull(activity.connection.service) }
                    val generation = service.serviceGeneration
                    node.stallTestResponse = true
                    clickControl(activity)
                    await("Silent probe must show a timeout") { remaining ->
                        node.stalledTests.get() > 0 && onUi("read timeout", remaining) {
                            activity.findViewById<TextView>(R.id.vpn_bar_delay).text.toString() ==
                                activity.getString(R.string.connection_test_timeout)
                        }
                    }
                    node.stallTestResponse = false
                    val previous = node.replies.get()
                    clickControl(activity)
                    awaitControl(activity, true) { node.replies.get() > previous }
                    checkSameNode(id, activity)
                    assertEquals(generation, service.serviceGeneration)
                    awaitMarker(18080, node.marker)
                }
            } finally { DataStore.connectionTestTimeoutMs = oldTimeout }
        } }
    }

    private fun startGroupBatch(activity: MainActivity, group: Long) {
        await("Fixture group is not the displayed URLTest target") { remaining ->
            onUi("start group batch", remaining) {
                val page = activity.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                    .singleOrNull { it.view?.isShown == true } ?: return@onUi false
                if (page.adapter.groupList.getOrNull(page.groupPager.currentItem)?.id != group) return@onUi false
                val item = page.toolbar.menu.findItem(R.id.action_url_test_all) ?: return@onUi false
                assertFalse("Previous batch still owns the token", DataStore.runningTest)
                assertTrue(page.onMenuItemClick(item))
                assertTrue("Batch did not acquire token", DataStore.runningTest)
                true
            }
        }
    }

    private fun appSocket() = Socket().apply {
        try {
            connect(InetSocketAddress("203.0.113.7", 18080), 3000)
            soTimeout = 3000
        } catch (e: IOException) { close(); throw e }
    }

    @Test fun serverClosedTcpTupleCanImmediatelyOpenAnotherTunnel() {
        Node("A-${UUID.randomUUID()}").use { a -> withVpnFixture(a) { group, _ ->
            DataStore.selectedProxy = importNodes(group, a).single()
            withRunningVpn {
                awaitMarker(18080, a.marker) // VPN ready; not a retry of either measured flow.
                val target = InetSocketAddress("203.0.113.7", 18080)
                var source: InetSocketAddress? = null
                repeat(3) { incarnation ->
                    val before = a.appConnects.get()
                    Socket().use { socket ->
                        // Let Android choose the first port, then reuse the exact address and port.
                        socket.reuseAddress = true
                        source?.let { socket.bind(it) }
                        socket.connect(target, 3000)
                        socket.soTimeout = 3000
                        socket.setSoLinger(true, 3) // Graceful FIN/ACK, not an abortive RST.
                        if (source == null) source = socket.localSocketAddress as InetSocketAddress
                        assertEquals("Source tuple #$incarnation", source, socket.localSocketAddress)
                        socket.getOutputStream().write("probe\n".toByteArray())
                        val reader = socket.getInputStream().bufferedReader()
                        assertEquals(a.marker, reader.readLine())
                        // The remote TUN endpoint actively closes and retains TIME_WAIT.
                        assertNull("Expected peer FIN before client close", reader.readLine())
                        assertEquals("Fresh A CONNECT #$incarnation", before + 1, a.appConnects.get())
                    }
                }
            }
        } }
    }

    // Return only stage names for the failed fixture flow, never raw core log lines.
    private fun coreStagesForFailedConnect(error: IOException): String = runCatching {
        val source = Regex("from /([0-9.]+) \\(port ([0-9]+)\\)").find(error.message.orEmpty())
            ?: return@runCatching "source unavailable"
        val endpoint = "${source.groupValues[1]}:${source.groupValues[2]}"
        val log = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "neko.log")
        log.useLines { lines ->
            var flow: String? = null
            val stages = linkedSetOf<String>()
            for (line in lines) {
                if (line.endsWith("inbound connection from $endpoint")) {
                    flow = Regex("\\[([0-9]+) [^]]+]").find(line)?.groupValues?.get(1)
                    stages.clear()
                    stages += "tun-in"
                }
                if (flow == null || "[$flow " !in line) continue
                if ("found package name:" in line) stages += "owner"
                if ("outbound connection to 203.0.113.7:18080" in line) stages += "dial-dispatched"
                if ("connection upload finished" in line) stages += "upload-finished"
                if ("connection download finished" in line) stages += "download-finished"
            }
            stages.joinToString(",").ifEmpty { "no matching TUN log" }
        }
    }.getOrDefault("fixture log unavailable")

    @Test fun sustainedControlAndGroupUrlTestsPreserveAppTraffic() {
        Node("A-${UUID.randomUUID()}").use { a -> Node("B-${UUID.randomUUID()}", a.path).use { b ->
            withVpnFixture(a) { group, _ ->
                val ids = importNodes(group, a, b)
                assertEquals(2, ids.size)
                DataStore.selectedProxy = ids.first()
                val store = DataStore.configurationStore
                val timeout = store.getString(Key.CONNECTION_TEST_TIMEOUT)
                val concurrency = store.getInt("connectionTestConcurrent")
                val savedLevel = store.getString(Key.LOG_LEVEL)
                val networkReset = DataStore.networkChangeResetConnections
                try {
                    DataStore.logLevel = 3 // include TUN and outbound events for this disposable fixture
                    // The emulator can switch its default Wi-Fi/cellular network during this
                    // long overlap test. Keep this fixture focused on route/connection behavior;
                    // handover-triggered box resets are covered by NetworkRecoveryTest.
                    DataStore.networkChangeResetConnections = false
                    DataStore.connectionTestTimeoutMs = 60_000
                    DataStore.connectionTestConcurrent = 2
                    withRunningVpn { activity ->
                        awaitControl(activity, true) { a.replies.get() == 2 }
                        val service = onUi("get VPN service") { checkNotNull(activity.connection.service) }
                        val beforeCancel = a.replies.get()
                        ReplyGate(replyAfterRelease = false).use { held ->
                            a.gate = held
                            val probe = service.createLatencyProbe(service.controlProbeSession)
                            val executor = Executors.newSingleThreadExecutor()
                            try {
                                val result = executor.submit<Int> { probe.measure() }
                                assertTrue("Control did not reach the measured GET", held.arrived.await(8, TimeUnit.SECONDS))
                                assertEquals(beforeCancel + 1, a.replies.get())
                                probe.cancel()
                                assertEquals("Cancellation must finish with the second reply still held",
                                    libcore.Libcore.ControlProbeCanceled, result.get(2, TimeUnit.SECONDS).toInt())
                            } finally {
                                a.gate = null
                                executor.shutdownNow()
                            }
                        }
                        appSocket().use { stream ->
                            val out = stream.getOutputStream()
                            val reader = stream.getInputStream().bufferedReader()
                            out.write("stream\n".toByteArray())
                            var sequence = 0
                            val previousFreshPorts = mutableSetOf<Int>()
                            fun checkTraffic() {
                                val n = ++sequence
                                out.write("$n\n".toByteArray())
                                assertEquals("Established TCP #$n", "${a.marker} $n", reader.readLine())
                                val accepted = a.accepted.get()
                                val connects = a.appConnects.get()
                                val freshSocket = try { appSocket() } catch (e: IOException) {
                                    // Capture evidence BEFORE releasing either suspended HTTP response.
                                    // Never retry the failing dial or accept a later success in its place.
                                    val sourcePort = Regex("from /[0-9.]+ \\(port ([0-9]+)\\)")
                                        .find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                                    val reused = sourcePort?.let { it in previousFreshPorts }
                                    throw AssertionError("Fresh dial #$n failed after established stream echoed #$n, reused port=$reused. " +
                                        "A accepts $accepted->${a.accepted.get()}, " +
                                        "A app CONNECTs $connects->${a.appConnects.get()}, " +
                                        "B app CONNECTs=${b.appConnects.get()}, core=${coreStagesForFailedConnect(e)}, " +
                                        "A probe replies=${a.replies.get()}, B probe replies=${b.replies.get()}", e)
                                }
                                freshSocket.use { fresh ->
                                    previousFreshPorts += fresh.localPort
                                    fresh.getOutputStream().write("probe\n".toByteArray())
                                    assertEquals("Fresh TCP #$n", a.marker, fresh.getInputStream().bufferedReader().readLine())
                                }
                            }
                            checkTraffic()
                            repeat(6) { round ->
                                runOverlapRound(activity, group, ids, a, b, round + 1, ::checkTraffic)
                            }
                        }
                    }
                } finally {
                    store.putString(Key.LOG_LEVEL, savedLevel)
                    store.putString(Key.CONNECTION_TEST_TIMEOUT, timeout)
                    store.putInt("connectionTestConcurrent", concurrency)
                    DataStore.networkChangeResetConnections = networkReset
                }
            }
        } }
    }

    private fun runOverlapRound(activity: MainActivity, group: Long, ids: List<Long>,
                                a: Node, b: Node, round: Int, checkTraffic: () -> Unit) {
        val dao = SagerDatabase.proxyDao
        dao.clearTestResults(group) // Require a new persisted result for both nodes every round.
        val aStart = a.replies.get()
        val bStart = b.replies.get()
        ReplyGate().use { batch ->
            b.gate = batch
            startGroupBatch(activity, group)
            assertTrue("Round $round: B never received its batch HEAD", batch.arrived.await(20, TimeUnit.SECONDS))
            // Drain A's batch HEAD before arming its gate: only a fresh control query can trip it.
            await("Round $round: missing batch RTT on A") { a.replies.get() == aStart + 1 }
            ReplyGate().use { manual ->
                a.gate = manual
                clickControl(activity)
                assertTrue("Round $round: measured control GET did not reach A", manual.arrived.await(10, TimeUnit.SECONDS))
                checkSameNode(ids.first(), activity)
                val end = SystemClock.elapsedRealtime() + 10_000
                do {
                    checkTraffic() // No retries. A disconnect or a single misrouted dial fails the round.
                    SystemClock.sleep(250)
                } while (SystemClock.elapsedRealtime() < end)
                assertTrue("Batch ended with a response outstanding", DataStore.runningTest)
            }
            awaitControl(activity, true) { a.replies.get() == aStart + 3 }
        }
        await("Round $round: batch did not finish") { !DataStore.runningTest }
        assertEquals("Round $round: B's completed batch HEAD", bStart + 1, b.replies.get())
        val rows = dao.getByGroup(group)
        assertEquals(ids.toSet(), rows.map { it.id }.toSet())
        for (row in rows) {
            assertTrue("Round $round: unsuccessful batch result for ${row.id} (status=${row.status})",
                row.status == 1 && row.ping >= 0 && row.error.isNullOrEmpty())
        }
        checkSameNode(ids.first(), activity)
        checkTraffic() // Same TCP stream also survived ephemeral box teardown.
    }

    private fun withVpnFixture(a: Node, test: (Long, MutableList<Long>) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertNull("CI must grant ACTIVATE_VPN on the disposable emulator", VpnService.prepare(ctx))
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val rules = SagerDatabase.rulesDao
        val oldGroup = DataStore.selectedGroup
        val oldProxy = DataStore.selectedProxy
        val oldCurrent = DataStore.currentProfile
        val oldMode = DataStore.serviceMode
        val oldRoute = DataStore.routeMode
        val oldApps = DataStore.proxyApps
        val oldSniff = DataStore.trafficSniffing
        val oldEnabled = rules.enabledRules().map { it.id }
        val group = groups.createGroup(ProxyGroup(name = "App route fixture", type = GroupType.BASIC,
            connectionTestOverride = a.testUrl))
        val created = mutableListOf<Long>()
        try {
            oldEnabled.forEach { rules.updateEnabled(it, false) }
            DataStore.serviceMode = Key.MODE_VPN
            DataStore.routeMode = 0
            DataStore.proxyApps = false
            DataStore.trafficSniffing = 0
            DataStore.selectedGroup = group
            test(group, created)
        } finally {
            created.forEach { rules.deleteById(it) }
            oldEnabled.forEach { rules.updateEnabled(it, true) }
            DataStore.selectedGroup = oldGroup
            DataStore.selectedProxy = oldProxy
            DataStore.currentProfile = oldCurrent
            DataStore.routeMode = oldRoute
            DataStore.serviceMode = oldMode
            DataStore.trafficSniffing = oldSniff
            DataStore.proxyApps = oldApps
            profiles.deleteByGroup(group)
            groups.deleteById(group)
        }
    }
}
