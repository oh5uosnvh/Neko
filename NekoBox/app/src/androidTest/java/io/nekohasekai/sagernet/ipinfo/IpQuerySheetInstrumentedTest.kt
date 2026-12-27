package io.nekohasekai.sagernet.ipinfo

import android.animation.ValueAnimator
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.LargeEditorSheet
import io.nekohasekai.sagernet.ui.StunActivity
import io.nekohasekai.sagernet.widget.motionEnabled
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IpQuerySheetInstrumentedTest {
    private fun View.tree(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).tree() } else emptyList()
    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private fun waitUntil(check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 6000L
        while (!check()) { check(SystemClock.uptimeMillis() < end) { "Query UI did not reach expected state" }; SystemClock.sleep(25) }
    }

    @Test fun entryResultMovesAsExitReportExpands() = verifyEntryFrames(entryFirst = true)

    @Test fun pendingEntryMovesBeforeItsResultArrives() = verifyEntryFrames(entryFirst = false)

    // Capture properties from the same pre-draw, not from separate, idle-synced UI reads.
    private data class Frame(val timeMs: Long, val y: Float, val cardHeight: Int, val exitHeight: Int, val ip: String?,
        val alpha: Float, val sx: Float, val sy: Float, val oldAlpha: Float, val oldScale: Float)

    private fun assertSwap(frames: List<Frame>, start: Float, end: Float, ip: String?, durationScale: Float) {
        val dir = if (end > start) 1 else -1
        assertTrue("No frames for $start → $end", frames.isNotEmpty())
        assertEquals("Jump on first bound draw: $frames", start, frames.first().y, .02f)
        assertEquals(end, frames.last().y, .02f)
        assertTrue("Unbound card or animated/reserved layout height: $frames", frames.all {
            it.ip == ip && it.cardHeight == end.toInt() && it.exitHeight == it.cardHeight
        })
        val steps = frames.zipWithNext()
        assertTrue("Reversed or faded backwards: $frames", steps.all { (a, b) ->
            (b.y - a.y) * dir >= -.02f && b.alpha >= a.alpha && b.sx >= a.sx && b.sy >= a.sy
        })
        val moving = steps.filter { (a, b) -> (b.y - a.y) * dir > .02f }
        assertTrue("Entry moved before the bound card started appearing: $frames",
            moving.firstOrNull()?.second?.let { it.alpha > 0f } == true)
        assertTrue("Need two draws with simultaneous travel, fade-in and two-axis growth: $frames",
            moving.count { (a, b) -> b.alpha > a.alpha && b.alpha < 1f && b.sx > a.sx &&
                b.sy > a.sy && b.sx < 1f && b.sy < 1f } >= 2)
        // At 1x the former 150 ms reveal could pass the draw-count checks above.
        // Require visible progress together well after that, excluding a settled/near-invisible tail.
        assertTrue("Reveal or entry travel finished too quickly: $frames", moving.any { (a, b) ->
            b.timeMs - frames.first().timeMs >= 210f * durationScale &&
                (b.y - start) / (end - start) in 0.1f..0.95f && b.alpha in 0.1f..0.95f &&
                b.alpha > a.alpha && b.sx > a.sx && b.sy > a.sy && b.sx < .99f && b.sy < .99f
        })
        assertTrue("Outgoing content did not fade/shrink during travel: $frames", moving.any { (a, b) ->
            b.oldAlpha < a.oldAlpha && b.oldScale < a.oldScale
        })
        frames.last().let { assertEquals(1f, it.alpha, 0f); assertEquals(1f, it.sx, 0f); assertEquals(1f, it.sy, 0f) }
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        ins.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    private fun withFrameSamplingScale(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 33) {
            action()
            return
        }
        fun settings(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            ins.uiAutomation.executeShellCommand("settings $command"),
        ).bufferedReader().use { it.readText().trim() }

        val previousSetting = settings("get global animator_duration_scale").toFloatOrNull()
        try {
            // The outgoing animation lasts only 90 ms at 1x. Give pre-draw
            // sampling enough time to see it even when the emulator drops frames.
            settings("put global animator_duration_scale 3.0")
            // The framework updates ValueAnimator's cached scale asynchronously;
            // do not turn that propagation race into a test failure.
            SystemClock.sleep(250L)
            action()
        } finally {
            if (previousSetting == null) settings("delete global animator_duration_scale")
            else settings("put global animator_duration_scale $previousSetting")
            SystemClock.sleep(250L)
        }
    }

    private fun verifyEntryFrames(entryFirst: Boolean) = withFrameSamplingScale {
        val entryReady = CompletableDeferred<String?>()
        var exitReady = CompletableDeferred<AddressReport?>()
        val address = AddressReport("9.9.9.9", "US", "City", "AS1", "Long organization name ".repeat(5), "", "", "", null, "")
        val source = object : QuerySource {
            override val selfTitle = "落地 IP"
            override suspend fun server() = entryReady.await()
            override suspend fun report(ip: String?) = if (ip == null) exitReady.await() else address.copy(ip = ip)
            override suspend fun addresses(host: String): List<String> = error("Unexpected lookup")
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String = error("Unexpected request")
        }
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var activity: StunActivity
            scenario.onActivity { activity = it }
            // Never wait for the busy ring to go idle while there is a gated request.
            org.junit.Assume.assumeTrue(onMain { activity.motionEnabled() })
            val durationScale = Settings.Global.getFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            val sheet = onMain { IpQueryDialog.show(activity) { source } }
            val root = onMain { sheet.window!!.decorView }
            val exit = onMain { root.tree().filterIsInstance<QueryExitSection>().single() }
            val entry = onMain { (exit.parent as ViewGroup).getChildAt(1) }
            fun entryLabel() = entry.tree().firstOrNull { it.contentDescription == "复制 IP：1.1.1.1" }
            fun entryFullyVisible() = entryLabel()?.let { label ->
                label.isShown && generateSequence(label) { it.parent as? View }.takeWhile { it !== entry }
                    .all { it.alpha == 1f && it.scaleX == 1f && it.scaleY == 1f }
            } == true
            val frames = mutableListOf<Frame>()
            var old = onMain { exit.getChildAt(0) }
            var afterDraw: (Frame) -> Unit = {}
            val listener = ViewTreeObserver.OnPreDrawListener {
                val card = exit.getChildAt(0)
                val ip = card.tree().firstOrNull { it.contentDescription?.startsWith("复制 IP：") == true }
                    ?.contentDescription?.toString()?.substringAfter("复制 IP：")
                val f = Frame(root.drawingTime, entry.y, card.height, exit.height, ip, card.alpha, card.scaleX, card.scaleY, old.alpha, old.scaleY)
                frames += f; afterDraw(f)
                root.postInvalidateOnAnimation()
                true
            }
            fun awaitPhase(name: String, ready: () -> Boolean) {
                val end = SystemClock.uptimeMillis() + 6_000L
                while (!onMain(ready)) {
                    check(SystemClock.uptimeMillis() < end) { "$name (entryFirst=$entryFirst): ${onMain { frames.takeLast(20) }}" }
                    SystemClock.sleep(12)
                }
            }
            fun settled(ip: String?) = frames.lastOrNull()?.let {
                it.ip == ip && it.cardHeight > 0 && it.y == it.cardHeight.toFloat() && it.alpha == 1f && it.sx == 1f && it.sy == 1f
            } == true
            fun refresh() {
                old = exit.getChildAt(0); frames.clear(); exitReady = CompletableDeferred()
                check(root.tree().single { it.contentDescription == "检测" }.performClick())
            }
            try {
                onMain { root.viewTreeObserver.addOnPreDrawListener(listener); root.invalidate() }
                awaitPhase("compact pending exit") { frames.size >= 3 && settled(null) }
                val start = onMain {
                    val note = old.tree().filterIsInstance<TextView>().single { it.text == "查询中…" }
                    val bounds = android.graphics.Rect().also { note.getDrawingRect(it) }
                    (entry.parent as ViewGroup).offsetDescendantRectToMyCoords(note, bounds)
                    // Allow the card's bottom padding and margin, but no result-sized placeholder.
                    assertTrue("Empty space below pending note: ${entry.y - bounds.bottom}px",
                        entry.y - bounds.bottom in 0f..(24 * activity.resources.displayMetrics.density))
                    if (entryFirst) check(entryReady.complete("1.1.1.1"))
                    entry.y
                }
                awaitPhase("entry order before exit") {
                    if (entryFirst) entryFullyVisible() else entryLabel() == null
                }
                onMain {
                    assertTrue("Moved before exit arrived: $frames", frames.all { it.y == start && it.ip == null })
                    frames.clear(); check(exitReady.complete(address))
                }
                awaitPhase("expanded exit") { settled(address.ip) }
                val expanded = onMain {
                    val end = entry.y
                    assertTrue(end > start); assertSwap(frames.toList(), start, end, address.ip, durationScale)
                    assertEquals(entryFirst, entryLabel() != null)
                    if (!entryFirst) check(entryReady.complete("1.1.1.1"))
                    end
                }
                awaitPhase("entry bound and detection enabled") {
                    entryFullyVisible() && entry.y == expanded && root.tree().any { it.contentDescription == "检测" && it.isEnabled }
                }
                if (!entryFirst) {
                    onMain { refresh() }
                    awaitPhase("completed collapse") { settled(null) }
                    onMain { assertSwap(frames.toList(), expanded, start, null, durationScale) }
                } else {
                    val taller = address.copy(ip = "8.8.8.8", org = List(3) { address.org }.joinToString("\n"))
                    var triggered = false
                    var beforeNewLayout = Float.NaN
                    // The old animator may tick again between the trigger draw and the next
                    // traversal. Sample immediately before the sibling's layout, not a vsync ago.
                    val beforeEntry = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        if (triggered && beforeNewLayout.isNaN() && exit.height > expanded) beforeNewLayout = entry.y
                    }
                    onMain {
                        exit.addOnLayoutChangeListener(beforeEntry)
                        afterDraw = { f ->
                            if (!triggered && f.ip == null && f.y > start + 1 && f.y < expanded - 1) {
                                triggered = true
                                root.post { old = exit.getChildAt(0); exitReady.complete(taller) }
                            }
                        }
                        refresh()
                    }
                    try {
                        awaitPhase("reversal completed") { settled(taller.ip) }
                        onMain {
                            val up = frames.indexOfFirst { it.ip == taller.ip }
                            val down = frames.take(up)
                            assertEquals(expanded, down.first().y, .02f)
                            assertTrue("No continuous collapse before reversal: $down", down.all { it.ip == null && it.y > start } &&
                                down.zipWithNext().all { (a, b) -> b.y <= a.y } && down.last().y < expanded)
                            assertTrue("Reached a stale endpoint before reversal: $beforeNewLayout", beforeNewLayout > start && beforeNewLayout < expanded)
                            assertTrue(entry.y > expanded)
                            assertSwap(frames.drop(up), beforeNewLayout, entry.y, taller.ip, durationScale)
                        }
                    } finally { onMain { exit.removeOnLayoutChangeListener(beforeEntry) } }
                }
            } finally {
                onMain { root.viewTreeObserver.removeOnPreDrawListener(listener); sheet.dismiss() }
            }
        }
    }

    @Test fun reportUsesUnifiedLookupAndKeepsCopyTargetsAndRouteCache() {
        val queries = mutableListOf<String?>(); val resolved = mutableListOf<String>()
        var activeRoute = QueryRoute(21, 1, System.nanoTime()); var servers = 0
        val extraRequests = mutableListOf<String>()
        fun fixture() = object : QuerySource {
            override val route = activeRoute.copy()
            override val selfTitle = if (hasEntry) "落地 IP" else "当前网络出口 IP（未连接）"
            override suspend fun server(): String { servers++; return "1.1.1.1" }
            override suspend fun addresses(host: String): List<String> { resolved += host; return listOf("8.8.8.8") }
            override suspend fun report(ip: String?): AddressReport? {
                queries += ip
                if (ip == null) return AddressReport.parsePublic(
                    """{"ip":"9.9.9.9","location":{"country":"US"},"asn":19281,"org":"Example Network",
                        "native":{"regCountry":"SG","verdict":"native"},"type":{"verdict":"hosting"},
                        "dnsbl":{"supported":true,"list":[{"status":"clean"}]}}""", null)
                val cc = if (ip == "8.8.8.8") "CN" else "US"
                return AddressReport.parse("""{"ip":"$ip","location":{"country":"$cc"}}""", ip)
            }
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? {
                extraRequests += url
                return null
            }
        }
        lateinit var sheet: LargeEditorSheet
        fun views() = sheet.window!!.decorView.tree()
        fun label(t: String) = views().filterIsInstance<TextView>().single { it.text.toString() == t }
        fun addr(ip: String) = views().single { it.contentDescription == "复制 IP：$ip" }
        fun manual(value: String) { views().filterIsInstance<EditText>().single { it.isShown }.setText(value); label("→").performClick() }
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { sheet = IpQueryDialog.show(it) { fixture() } }; ins.waitForIdleSync()
            try {
                scenario.onActivity {
                    assertTrue(resolved.isEmpty())
                    val field = views().filterIsInstance<EditText>().single { it.isShown }
                    val icon = (field.parent as ViewGroup).tree().filterIsInstance<ImageView>().single()
                    assertNull(icon.background); assertNotNull(icon.colorFilter)
                    assertFalse(views().filterIsInstance<TextView>().any { it.text.toString() in setOf("报告", "AI", "流媒体") })
                    val oldLabels = listOf("本地", "三网", "配置拨测", "第三方测点")
                    assertFalse(views().filterIsInstance<TextView>().any { label -> oldLabels.any { it in label.text } })
                    assertEquals(2, queries.size)
                    assertEquals(setOf(null, "1.1.1.1"), queries.toSet())
                    val exitCard = (label("落地 IP").parent as ViewGroup).tree()
                    assertTrue(exitCard.contains(addr("9.9.9.9")))
                    val facts = listOf("注册地" to "🇸🇬 新加坡", "原生性" to "原生 IP", "类型" to "机房", "黑名单" to "干净")
                    facts.forEach { (heading, value) ->
                        val key = label(heading)
                        assertTrue(exitCard.contains(key))
                        assertTrue((key.parent as ViewGroup).tree().contains(label(value)))
                    }
                    assertTrue((label("注册地").parent as View).parent === (label("原生性").parent as View).parent)
                    assertTrue((label("类型").parent as View).parent === (label("黑名单").parent as View).parent)
                    assertTrue((label("入口 IP").parent as ViewGroup).tree().contains(addr("1.1.1.1")))
                    addr("1.1.1.1").performClick()
                    assertEquals("1.1.1.1", (it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString())
                    manual("manual.example")
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(listOf("manual.example"), resolved)
                    val manualCard = label("搜索结果").parent as ViewGroup
                    assertTrue(addr("8.8.8.8") in manualCard.tree()); assertFalse(manualCard.tree().filterIsInstance<TextView>().any { it.text == "黑名单" })
                    assertFalse(views().filterIsInstance<TextView>().any { it.text in listOf("落地 IP", "入口 IP", "黑名单") })
                    views().single { it.contentDescription == "检测" }.performClick()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(listOf("manual.example", "manual.example"), resolved)
                    assertEquals(2, queries.count { it == "8.8.8.8" })
                    manual("2001:4860:4860::8888")
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(addr("2001:4860:4860::8888").isShown); assertEquals(2, resolved.size)
                    assertEquals(1, servers); assertEquals(1, queries.count { it == null })
                    views().single { it.contentDescription == "返回当前节点" }.performClick()
                    assertTrue(addr("1.1.1.1").isShown); assertFalse(views().filterIsInstance<TextView>().any { it.text == "搜索结果" })
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    val reports = queries.toList()
                    sheet.dismiss(); sheet = IpQueryDialog.show(it) { fixture() }
                    assertTrue(addr("9.9.9.9").isShown); assertTrue(addr("1.1.1.1").isShown)
                    assertTrue(label("机房").isShown)
                    assertEquals(reports, queries); assertEquals(1, servers)
                    views().single { it.contentDescription == "检测" }.performClick()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(2, servers); assertEquals(2, queries.count { it == null })
                    activeRoute = activeRoute.copy(profileId = 22); QueryRouteChanges.changed()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(3, servers); assertEquals(3, queries.count { it == null })
                    activeRoute = activeRoute.copy(profileId = null); QueryRouteChanges.changed()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(label("当前网络出口 IP（未连接）").isShown)
                    assertFalse(views().filterIsInstance<TextView>().any { it.text == "入口 IP" })
                    assertEquals(3, servers); assertEquals(4, queries.count { it == null })
                    manual("8.8.8.8"); manual("")
                    assertTrue("Unexpected requests: $extraRequests", extraRequests.isEmpty())
                    assertTrue(label("当前网络出口 IP（未连接）").isShown); assertEquals(3, servers)
                }
            } finally { scenario.onActivity { sheet.dismiss() } }
        }
    }

    @Test fun interruptedReportResumesOnceAndCompletedReportStaysBound() {
        val firstCancelled = CountDownLatch(1)
        var reports = 0
        val fixture = object : QuerySource {
            override val selfTitle = "当前网络出口 IP（未连接）"
            override val hasEntry = false
            override suspend fun server(): String = error("Unexpected entry query")
            override suspend fun addresses(host: String): List<String> = error("Unexpected DNS lookup")
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String = error("Unexpected request: $url")
            override suspend fun report(ip: String?): AddressReport {
                assertNull(ip)
                reports++
                // The first request stays pending until ON_STOP cancels it. The restarted
                // request can finish immediately, without waiting on an idle-sync callback.
                if (reports == 1) try {
                    awaitCancellation()
                } catch (cancel: CancellationException) {
                    if (cancel !is TimeoutCancellationException) firstCancelled.countDown()
                    throw cancel
                }
                return AddressReport("9.9.9.9", "US", "", "", "", "", "", "", null, "")
            }
        }
        lateinit var sheet: LargeEditorSheet
        fun action() = sheet.window!!.decorView.tree().filterIsInstance<QueryAction>().single()
        val coverClass = io.nekohasekai.sagernet.ui.AssetsActivity::class.java
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val monitor = ins.addMonitor(coverClass.name, null, false)
            var cover: android.app.Activity? = null
            try {
                scenario.onActivity {
                    sheet = IpQueryDialog.show(it) { fixture }
                    assertEquals(1, reports)
                    assertEquals("检测中", action().contentDescription)
                    assertFalse(action().isEnabled)
                    // Cover the host in the same UI turn that observed the pending request.
                    it.startActivity(android.content.Intent(it, coverClass))
                }
                cover = checkNotNull(monitor.waitForActivityWithTimeout(6_000L)) { "Cover activity did not launch" }
                assertTrue("ON_STOP must cancel the pending report before its timeout",
                    firstCancelled.await(6, TimeUnit.SECONDS))
                ins.runOnMainSync { cover?.finish() }
                waitUntil { scenario.state == Lifecycle.State.RESUMED }
                scenario.onActivity {
                    assertEquals(2, reports)
                }
                waitUntil {
                    var ready = false
                    scenario.onActivity { ready = action().isEnabled && action().contentDescription == "检测" }
                    ready
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity {
                    assertEquals(2, reports)
                    assertTrue(sheet.window!!.decorView.tree().any { it.contentDescription == "复制 IP：9.9.9.9" })
                }
            } finally {
                ins.removeMonitor(monitor)
                ins.runOnMainSync { cover?.let { if (!it.isFinishing && !it.isDestroyed) it.finish() }; sheet.dismiss() }
            }
        }
    }
}
