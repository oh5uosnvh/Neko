package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.LatencyTestStrip
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class UrlTestScrollInstrumentedTest {
    @Test fun startUrlTestAndImmediatelyDragToBottomWithoutReplayingCardMotion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        assertFalse("A previous latency run still owns the test token", DataStore.runningTest)
        LoopbackProbe().use { probe ->
            val store = DataStore.configurationStore
            val oldGroup = store.getLong(Key.PROFILE_GROUP)
            val oldTimeout = store.getString(Key.CONNECTION_TEST_TIMEOUT)
            val oldConcurrency = store.getInt("connectionTestConcurrent")
            val oldHidden = store.getBoolean("hideFailedNodeCards")
            val oldFilter = store.getBoolean("customNodeFilterEnabled")
            val db = SagerDatabase.instance
            val dao = SagerDatabase.proxyDao
            val groups = SagerDatabase.groupDao
            val group = groups.createGroup(ProxyGroup(name = "URL test scroll fixture", order = GroupOrder.ORIGIN,
                userOrder = groups.nextOrder() ?: 1L, connectionTestOverride = probe.url))
            try {
                val ids = dao.insertAndGetIds((1..COUNT).map { index ->
                    ProxyEntity(groupId = group, userOrder = index.toLong(), status = 1, ping = OLD_PING).apply {
                        putBean(ConfigBean().applyDefaultValues().apply {
                            name = "URL test fixture $index"
                            config = """{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}"""
                        })
                    }
                })
                DataStore.selectedGroup = group
                DataStore.connectionTestTimeoutMs = 25_000
                DataStore.connectionTestConcurrent = 64
                DataStore.hideFailedNodeCards = false
                DataStore.customNodeFilterEnabled = false
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    lateinit var config: ConfigurationFragment
                    lateinit var list: ConfigurationNodeList
                    await(scenario, "fixture cards at the top") { host ->
                        val page = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                            .singleOrNull { it.view != null && !it.isHidden } ?: return@await false
                        if (page.adapter.groupList.getOrNull(page.groupPager.currentItem)?.id != group) return@await false
                        val cards = page.getCurrentGroupFragment()?.view
                            ?.findViewById<ConfigurationNodeList>(R.id.configuration_list) ?: return@await false
                        if (!cards.isShown || cards.adapter?.itemCount != COUNT || cards.hasPendingAdapterUpdates() ||
                            cards.canScrollVertically(-1) || !cards.canScrollVertically(1) ||
                            cards.findViewHolderForItemId(ids.first())?.itemView?.visibility != View.VISIBLE
                        ) return@await false
                        config = page
                        list = cards
                        true
                    }
                    val lastId = ids.last()
                    val stored = instrumentation.targetContext.getString(R.string.available, OLD_PING)
                    var activeThumb: BottomDrag? = null
                    var motionStart = 0L
                    val visibleCards = LinkedHashMap<Long, TextView>()
                    var firstBind: String? = null
                    fun spinning(label: TextView): Boolean {
                        val slot = label.parent as android.view.ViewGroup
                        return (0 until slot.childCount).any { i ->
                            val spinner = slot.getChildAt(i) as? io.nekohasekai.sagernet.widget.LatencySpinnerView
                            spinner?.isShown == true && spinner.hasAnimationStarted
                        }
                    }
                    var frameFailure: String? = null
                    var maxChangedPerFrame = 0
                    val changed = mutableSetOf<Long>()
                    val sample = ViewTreeObserver.OnPreDrawListener {
                        list.findViewHolderForItemId(lastId)?.itemView?.let { row ->
                            if (row.visibility == View.VISIBLE && firstBind == null) {
                                val label = row.findViewById<TextView>(R.id.profile_status)
                                firstBind = if (isSettled(label)) label.text.toString() else "pending or animated"
                            }
                        }
                        var changedThisFrame = 0
                        visibleCards.forEach { (id, label) ->
                            val attached = list.findViewHolderForItemId(id)?.itemView
                                ?.findViewById<TextView>(R.id.profile_status)
                            when {
                                attached !== label -> frameFailure = "Bottom card $id was replaced"
                                spinning(label) && id !in changed -> Unit
                                !isSettled(label) -> frameFailure = "Bottom card $id stalled or replayed a transition"
                                label.text.toString() != stored -> {
                                    if (changed.add(id)) changedThisFrame++
                                }
                                id in changed -> frameFailure = "Bottom card $id reverted to its old result"
                            }
                        }
                        maxChangedPerFrame = maxOf(maxChangedPerFrame, changedThisFrame)
                        true
                    }
                    try {
                        scenario.onActivity {
                            list.viewTreeObserver.addOnPreDrawListener(sample)
                            // Wake the accent thumb without leaving the top. Start through the real menu
                            // branch, then send DOWN/MOVE in the same UI turn, before probe fan-out.
                            list.scrollBy(0, 1)
                            list.scrollBy(0, -1)
                            val item = checkNotNull(config.toolbar.menu.findItem(R.id.action_url_test_all))
                            assertTrue(config.onMenuItemClick(item))
                            assertTrue("URL Test did not reserve its token", DataStore.runningTest)
                            motionStart = SystemClock.uptimeMillis()
                            val thumb = BottomDrag(list)
                            activeThumb = thumb
                            thumb.grab()
                            // Force the old lost-MOVE path with an off-screen payload. The last
                            // holder must still bind naturally after this single MOVE.
                            assertEquals(null, list.findViewHolderForItemId(lastId))
                            checkNotNull(list.adapter).notifyItemChanged(COUNT - 1, "url-scroll-test")
                            assertTrue("The MOVE must hit the adapter update gate", list.hasPendingAdapterUpdates())
                            thumb.moveToBottom()
                        }
                        fun bottomState(host: MainActivity): String {
                            val strip = host.findViewById<LatencyTestStrip>(R.id.latency_test_strip)
                            val cards = (0 until list.childCount).joinToString { i ->
                                val row = list.getChildAt(i)
                                val label = row.findViewById<TextView>(R.id.profile_status)
                                val slot = label.parent as android.view.ViewGroup
                                val dot = (0 until slot.childCount).map(slot::getChildAt)
                                    .filterIsInstance<io.nekohasekai.sagernet.widget.LatencySpinnerView>().firstOrNull()
                                "${list.getChildViewHolder(row).itemId}:row=${row.visibility},label=${label.visibility}," +
                                    "dot=${dot?.visibility}/${dot?.isShown}/${dot?.hasAnimationStarted},y=${row.top}"
                            }
                            return "${checkNotNull(activeThumb).debugState()} ${list.scrollThumbDebugState()} cards=[$cards] " +
                                "canScrollUp=${list.canScrollVertically(-1)} canScrollDown=${list.canScrollVertically(1)} " +
                                "firstBind=$firstBind lastHolder=${list.findViewHolderForItemId(lastId) != null} " +
                                "pendingUpdates=${list.hasPendingAdapterUpdates()} items=${list.adapter?.itemCount} " +
                                "token=${DataStore.runningTest} strip=${strip?.state} " +
                                "stripTotal=${strip?.displayedTotal} stripDone=${strip?.displayedDone} " +
                                "requests=${probe.requests.get()}"
                        }
                        try {
                            await(scenario, "running URL Test with a newly bound bottom card", details = ::bottomState) { host ->
                                val strip = host.findViewById<LatencyTestStrip>(R.id.latency_test_strip)
                                list.ownsScrollThumbDrag && !list.canScrollVertically(1) && list.canScrollVertically(-1) &&
                                    firstBind != null && strip?.state == LatencyTestStrip.State.RUNNING &&
                                    strip.displayedTotal == COUNT && probe.requests.get() > 0 &&
                                    (0 until list.childCount).map(list::getChildAt).filter { it.visibility == View.VISIBLE }
                                        .all { spinning(it.findViewById(R.id.profile_status)) }
                            }
                        } catch (e: AssertionError) {
                            // Query only this synthetic loopback group, on the instrumentation thread.
                            val failures = dao.getByGroup(group).mapNotNull { it.error?.take(240) }
                                .filter { it.isNotBlank() }.groupingBy { it }.eachCount()
                            throw AssertionError("${e.message}; loopback node errors: $failures", e)
                        }
                        scenario.onActivity {
                            assertEquals(0, it.findViewById<LatencyTestStrip>(R.id.latency_test_strip).displayedDone)
                            for (index in 0 until list.childCount) {
                                val row = list.getChildAt(index)
                                if (row.visibility != View.VISIBLE) continue
                                val holder = list.getChildViewHolder(row)
                                val label = row.findViewById<TextView>(R.id.profile_status)
                                assertTrue("Pending bottom card must keep spinning during drag", spinning(label))
                                visibleCards[holder.itemId] = label
                            }
                            assertTrue("No real bottom holder sampled", lastId in visibleCards)
                        }
                        // No reply has been sent: every GET is a distinct node's first probe.
                        await(scenario, "64 simultaneous native URLTest requests", timeoutMs = 15_000L,
                            details = ::bottomState) { probe.requests.get() == 64 }
                        probe.release.countDown()
                        await(scenario, "the real URL Test to persist while the thumb is still held", timeoutMs = 20_000L,
                            details = ::bottomState) {
                            !DataStore.runningTest && SystemClock.uptimeMillis() - motionStart >= 150L
                        }
                        val rows = dao.getByGroup(group).associateBy { it.id }
                        assertEquals(COUNT, rows.size)
                        assertTrue("Every node must succeed through the loopback URL", rows.values.all {
                            it.status == 1 && it.ping in 0 until OLD_PING && it.error.isNullOrEmpty()
                        })
                        assertEquals("The native URL test takes two RTT samples per node", COUNT * 2, probe.requests.get())
                        scenario.onActivity {
                            assertTrue(list.scrollThumbDebugState(), list.ownsScrollThumbDrag)
                            assertFalse("Thumb hold must still suppress sorting and label transitions",
                                list.canAnimateLatencyCards())
                            assertFalse("List moved away from the bottom during persistence", list.canScrollVertically(1))
                            assertEquals(null, frameFailure)
                            // Keep the thumb held until all visible measured results have arrived.
                        }
                        await(scenario, "all sampled bottom cards to show the persisted result", timeoutMs = 3_000L,
                            details = { "changed=${changed.size}/${visibleCards.size} frameFailure=$frameFailure " +
                                "maxChangedPerFrame=$maxChangedPerFrame ${list.scrollThumbDebugState()}" }) {
                            changed.size == visibleCards.size
                        }
                        scenario.onActivity { host ->
                            assertEquals(null, frameFailure)
                            assertTrue(list.ownsScrollThumbDrag)
                            checkNotNull(activeThumb).release()
                            assertTrue("Card results did not drain in bounded frames: $maxChangedPerFrame",
                                maxChangedPerFrame in 1..CardLatencyRenderQueue.MAX_CARDS_PER_FRAME)
                            visibleCards.forEach { (id, label) ->
                                val measured = checkNotNull(rows[id])
                                assertEquals(host.getString(R.string.available, measured.ping), label.text.toString())
                                assertTrue(isSettled(label))
                            }
                        }
                    } finally {
                        probe.release.countDown()
                        scenario.onActivity {
                            activeThumb?.cancel()
                            list.viewTreeObserver.removeOnPreDrawListener(sample)
                        }
                    }
                }
            } finally {
                db.runInTransaction {
                    dao.deleteByGroup(group)
                    groups.deleteById(group)
                }
                store.putLong(Key.PROFILE_GROUP, oldGroup)
                store.putString(Key.CONNECTION_TEST_TIMEOUT, oldTimeout)
                store.putInt("connectionTestConcurrent", oldConcurrency)
                store.putBoolean("hideFailedNodeCards", oldHidden)
                store.putBoolean("customNodeFilterEnabled", oldFilter)
            }
        }
    }

    private fun isSettled(label: TextView) = label.visibility == View.VISIBLE &&
        label.alpha == 1f && label.scaleX == 1f && label.scaleY == 1f

    private fun await(scenario: ActivityScenario<MainActivity>, stage: String, timeoutMs: Long = 8_000L,
                      details: ((MainActivity) -> String)? = null, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            var observed = false
            var failure: String? = null
            scenario.onActivity { host ->
                observed = ready(host)
                if (!observed && SystemClock.uptimeMillis() >= deadline) {
                    failure = "Timed out waiting for $stage" + (details?.invoke(host)?.let { ": $it" } ?: "")
                }
            }
            if (observed) return
            failure?.let { throw AssertionError(it) }
            SystemClock.sleep(16)
        }
    }

    private class BottomDrag(private val list: ConfigurationNodeList) {
        private val density = list.resources.displayMetrics.density
        private val x = list.width - 6f * density
        private val start = list.paddingTop + 12f * density
        private val bottom = (list.height - list.paddingBottom - 1).toFloat()
        private val downTime = SystemClock.uptimeMillis()
        private var held = false
        private var pendingAtMove: Boolean? = null

        fun debugState() = "down=($x,$start) moveY=$bottom pendingAtMove=$pendingAtMove " +
            "elapsedMs=${SystemClock.uptimeMillis() - downTime} list=${list.width}x${list.height} " +
            "paddingTop=${list.paddingTop} paddingBottom=${list.paddingBottom}"

        fun grab() {
            held = true
            assertTrue("DOWN was not handled: ${debugState()}", touch(MotionEvent.ACTION_DOWN, start))
            assertOwned("DOWN")
        }
        fun moveToBottom() {
            pendingAtMove = list.hasPendingAdapterUpdates()
            assertTrue("MOVE was not handled: ${debugState()}", touch(MotionEvent.ACTION_MOVE, bottom))
            assertOwned("MOVE")
        }
        fun release() {
            assertOwned("before UP")
            assertTrue(touch(MotionEvent.ACTION_UP, bottom))
            held = false
            assertFalse(list.scrollThumbDebugState(), list.ownsScrollThumbDrag)
        }
        private fun assertOwned(action: String) {
            assertTrue("Thumb did not own $action: ${debugState()} ${list.scrollThumbDebugState()}",
                list.ownsScrollThumbDrag)
        }
        fun cancel() {
            if (held) touch(MotionEvent.ACTION_CANCEL, bottom)
            held = false
        }
        private fun touch(action: Int, y: Float): Boolean {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            return try { list.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private class LoopbackProbe : Closeable {
        private val listener = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        private val workers = Executors.newCachedThreadPool()
        val url = "http://127.0.0.1:${listener.localPort}/generate_204"
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        private val acceptor = thread(name = "url-test-loopback", isDaemon = true) {
            try {
                while (!listener.isClosed) {
                    val socket = listener.accept()
                    workers.execute {
                        socket.use { client ->
                            client.soTimeout = 3_000
                            val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                            if (input.readLine()?.startsWith("GET /generate_204 HTTP/") == true) {
                                var header = input.readLine()
                                while (!header.isNullOrEmpty()) header = input.readLine()
                                requests.incrementAndGet()
                                if (release.await(30, TimeUnit.SECONDS)) {
                                    client.getOutputStream().write(
                                        "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII),
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: SocketException) {
                if (!listener.isClosed) throw e
            }
        }
        override fun close() {
            release.countDown()
            listener.close()
            acceptor.join(3_000L)
            workers.shutdownNow()
        }
    }

    private companion object {
        // Exceeds the eager hydration window, so the bottom card is genuinely first-bound.
        const val COUNT = 96
        const val OLD_PING = 120_000
    }
}
