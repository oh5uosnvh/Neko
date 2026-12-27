package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.backup.BackupRepository
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Same group sizes and import envelope as the local report; no names, endpoints or secrets from it. */
@RunWith(AndroidJUnit4::class)
class GroupTimingStressInstrumentedTest {
    private val groupSizes = intArrayOf(
        46, 46, 46, 46, 48, 48, 57, 38, 33, 37, 121, 92, 56, 42, 83, 76,
        76, 43, 148, 15, 46, 8, 43, 1, 42, 77, 77, 77, 45, 3, 61, 62,
        62, 58, 58, 62, 48, 58, 57, 62, 33, 43, 226, 11, 34, 62, 63, 63,
        63, 19, 69, 69, 14, 14, 14, 26, 19, 11, 16, 16, 16, 13, 7, 6,
        2, 12, 14, 15, 9, 39, 12, 64, 44, 33, 44, 42, 42, 70, 56, 30,
        30, 31, 31, 31, 31, 31, 31, 12, 88, 88, 88, 88, 88, 88, 88, 88,
        88, 88, 88, 61, 61, 61, 61, 61, 8, 63, 63, 124, 124, 124, 124, 125,
        124, 124, 127, 42, 29, 109, 161, 17, 10, 26, 16, 16, 6, 6, 9, 51,
        51, 51, 26, 63, 109, 94, 83, 94, 76, 14, 14, 14, 188, 14, 0, 57,
        2,
    )

    @Test fun customAreaSwitchDisablesOnlyFingerPagingAndPersists() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val store = DataStore.configurationStore
        val previous = store.getBoolean(Key.SWIPE_TO_SWITCH_GROUP)
        store.remove(Key.SWIPE_TO_SWITCH_GROUP)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var configuration: ConfigurationFragment
                await(scenario, "configuration pager enabled by default") { host ->
                    val page = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                        .firstOrNull { it.view != null && !it.isHidden } ?: return@await false
                    configuration = page
                    page.groupPager.isUserInputEnabled && page.groupPager.width > 0
                }
                fun openCustomArea() {
                    scenario.onActivity { host -> assertTrue(host.displayFragmentWithId(R.id.nav_builtin_templates)) }
                }
                fun toggle(expectedChecked: Boolean) {
                    lateinit var toggle: ReferenceSwitch
                    await(scenario, "custom area animated switch") { host ->
                        val view = host.supportFragmentManager.fragments.filterIsInstance<BuiltInTemplatesFragment>()
                            .firstOrNull { !it.isHidden }?.view ?: return@await false
                        val matches = ArrayList<View>()
                        view.findViewsWithText(matches, host.getText(R.string.swipe_to_switch_group),
                            View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                        toggle = matches.filterIsInstance<ReferenceSwitch>().singleOrNull() ?: return@await false
                        toggle.isShown
                    }
                    scenario.onActivity {
                        assertEquals(expectedChecked, toggle.isChecked)
                        toggle.performClick() // CompoundButton toggles even without a separate click listener.
                    }
                    assertEquals(!expectedChecked, DataStore.swipeToSwitchGroup)
                }
                openCustomArea()
                toggle(true)
                scenario.onActivity { host -> assertTrue(host.displayFragmentWithId(R.id.nav_configuration)) }
                await(scenario, "retained configuration pager disabled") {
                    !configuration.isHidden && !configuration.groupPager.isUserInputEnabled
                }
                scenario.onActivity {
                    val pager = configuration.groupPager
                    val before = pager.currentItem
                    val down = SystemClock.uptimeMillis()
                    for (step in 0..10) {
                        val action = when (step) {
                            0 -> MotionEvent.ACTION_DOWN
                            10 -> MotionEvent.ACTION_UP
                            else -> MotionEvent.ACTION_MOVE
                        }
                        val event = MotionEvent.obtain(down, down + step * 25L, action,
                            pager.width * (.85f - step * .07f), pager.height / 2f, 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { pager.dispatchTouchEvent(event) } finally { event.recycle() }
                        assertEquals(ViewPager2.SCROLL_STATE_IDLE, pager.scrollState)
                        assertEquals(before, pager.currentItem)
                    }
                }
                openCustomArea()
                toggle(false)
                scenario.onActivity { host -> assertTrue(host.displayFragmentWithId(R.id.nav_configuration)) }
                await(scenario, "configuration pager re-enabled") {
                    !configuration.isHidden && configuration.groupPager.isUserInputEnabled
                }
            }
        } finally {
            store.putBoolean(Key.SWIPE_TO_SWITCH_GROUP, previous)
        }
    }

    @Test fun importedLargeBackupSwitchesAtEverySupportedDuration() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val oldDuration = DataStore.pageTransitionDurationMs
        val oldGroup = DataStore.selectedGroup
        val oldProxy = DataStore.selectedProxy
        val groups = JSONArray()
        val profiles = JSONArray()
        var sequence = 0L
        groupSizes.forEachIndexed { index, count ->
            val id = index + 1L
            groups.put(BackupRepository.encodeParcel(ProxyGroup(id = id, userOrder = id, name = "Motion fixture $id")))
            repeat(count) { row ->
                val proxy = ProxyEntity(id = ++sequence, groupId = id, userOrder = row + 1L)
                    .putBean(SOCKSBean().apply {
                        name = "Fixture card ${row + 1}"
                        serverAddress = "192.0.2.1"
                        serverPort = 1080
                        initializeDefaultValues()
                    })
                profiles.put(BackupRepository.encodeParcel(proxy))
            }
        }
        assertEquals(7738L, sequence)
        val plan = BackupRepository.prepare(JSONObject().put("version", 1).put("groups", groups)
            .put("profiles", profiles), BackupRepository.Selection(true, false, false))
        val imported = BackupRepository.append(plan)
        try {
            assertEquals(145, imported.size)
            DataStore.selectedGroup = imported.first().id
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var page: ConfigurationFragment
                await(scenario, "initial imported group") { host ->
                    val candidate = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                        .firstOrNull { it.view != null && !it.isHidden } ?: return@await false
                    if (!imported.all { candidate.adapter.containsItem(it.id) } ||
                        candidate.adapter.groupList.getOrNull(candidate.groupPager.currentItem)?.id != imported.first().id
                    ) return@await false
                    page = candidate
                    true
                }
                val largest = groupSizes.indices.maxBy { groupSizes[it] }
                val empty = groupSizes.indexOf(0)
                val target = imported[largest].id
                val targetProxy = SagerDatabase.proxyDao.getIdsByGroup(target).first()
                // Exercise the real locator from a cold distant group and back, not a
                // direct request to its transition coordinator.
                var firstGroupId = 0L
                scenario.onActivity {
                    firstGroupId = page.adapter.groupList.first().id
                    DataStore.selectedProxy = targetProxy
                }
                fun locateAndSettle(id: Long) {
                    scenario.onActivity {
                        val locator = page.requireView().findViewById<View>(R.id.native_topbar_jump)
                        assertTrue(locator.isShown)
                        assertTrue(locator.performClick())
                    }
                    await(scenario, "top bar locator: $id") {
                        page.adapter.groupList.getOrNull(page.groupPager.currentItem)?.id == id &&
                            page.adapter.groupList.getOrNull(page.tabLayout.selectedTabPosition)?.id == id &&
                            page.groupPager.isUserInputEnabled && page.groupPager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
                            DataStore.selectedGroup == id
                    }
                }
                locateAndSettle(target)
                locateAndSettle(firstGroupId)
                val frames = FrameIntervals()
                for (duration in PageTransitionTiming.MIN_MS..PageTransitionTiming.MAX_MS step PageTransitionTiming.STEP_MS) {
                    scenario.onActivity { frames.start() }
                    try {
                        for ((way, index) in listOf(0 to largest, 1 to empty, 2 to 0)) {
                            val id = imported[index].id
                            scenario.onActivity { host ->
                                DataStore.pageTransitionDurationMs = duration
                                val position = page.adapter.groupList.indexOfFirst { it.id == id }
                                assertTrue(position >= 0)
                                when (way) {
                                    0 -> assertTrue(page.tabLayout.getTabAt(position)!!.view.performClick())
                                    1 -> page.requestGroupPage(position) // same route as the quick picker after dismiss
                                    else -> {
                                        // Exercise the post-navigation handoff used by the Groups locator.
                                        assertSame(host, page.activity)
                                        page.selectGroupAfterNavigation(id)
                                    }
                                }
                            }
                            val observed = linkedSetOf<String>()
                            await(scenario, "$duration ms, route $way, group #$index", details = {
                                "target=$id; states=${observed.toList().takeLast(8)}"
                            }) {
                                val pagerId = page.adapter.groupList.getOrNull(page.groupPager.currentItem)?.id
                                val tabId = page.adapter.groupList.getOrNull(page.tabLayout.selectedTabPosition)?.id
                                val storedId = DataStore.selectedGroup
                                val input = page.groupPager.isUserInputEnabled
                                val scroll = page.groupPager.scrollState
                                val cards = page.getCurrentGroupFragment()?.adapter
                                val contentReady = pagerId == id && cards != null && cards.itemCount == groupSizes[index] &&
                                    cards.isPageReady("", false)
                                observed.add("pager=$pagerId tab=$tabId stored=$storedId input=$input scroll=$scroll " +
                                    if (pagerId == id && !contentReady) cards?.drawGateStatus("", false).orEmpty() else "")
                                pagerId == id && tabId == id && storedId == id && input &&
                                    scroll == ViewPager2.SCROLL_STATE_IDLE && contentReady
                            }
                        }
                    } finally {
                        scenario.onActivity { frames.stop(duration) }
                    }
                }
            }
        } finally {
            DataStore.pageTransitionDurationMs = oldDuration
            DataStore.selectedProxy = oldProxy
            DataStore.selectedGroup = oldGroup
            SagerDatabase.instance.runInTransaction {
                SagerDatabase.proxyDao.deleteByGroup(imported.map { it.id }.toLongArray())
                SagerDatabase.groupDao.deleteGroup(imported)
            }
        }
    }

    private class FrameIntervals : Choreographer.FrameCallback {
        private val intervals = ArrayList<Long>()
        private var previous = 0L

        fun start() {
            intervals.clear()
            previous = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (previous != 0L) intervals.add(frameTimeNanos - previous)
            previous = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun stop(duration: Int) {
            Choreographer.getInstance().removeFrameCallback(this)
            val sorted = intervals.sorted()
            val p95 = sorted.getOrNull((sorted.size - 1) * 95 / 100) ?: 0L
            Log.i("NekoMotionStress", "${duration}ms count=${sorted.size} p95Ms=${p95 / 1e6} " +
                "maxMs=${(sorted.lastOrNull() ?: 0L) / 1e6} gapsOver32ms=${sorted.count { it > 32_000_000L }}")
        }
    }

    private fun await(
        scenario: ActivityScenario<MainActivity>,
        stage: String,
        details: () -> String = { "" },
        ready: (MainActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        do {
            var done = false
            scenario.onActivity { done = ready(it) }
            if (done) return
            SystemClock.sleep(24)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Group timing stress timed out: $stage ${details()}")
    }
}
