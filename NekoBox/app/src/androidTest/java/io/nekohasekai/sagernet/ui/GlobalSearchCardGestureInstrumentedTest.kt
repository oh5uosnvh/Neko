package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Point
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlobalSearchCardGestureInstrumentedTest {
    @Test fun longPressRevealsResultInOwnerGroupWithoutSelectingItOnRelease() = exercise(longPress = true)

    @Test fun shortTapOnGlobalResultSelectsIt() = exercise(longPress = false)

    private fun exercise(longPress: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val groups = SagerDatabase.groupDao
        val nodes = SagerDatabase.proxyDao
        val store = DataStore.configurationStore
        val saved = listOf(Key.PROFILE_GROUP, Key.PROFILE_ID).associateWith(store::getLong)
        val created = mutableListOf<Long>()
        val query = "GestureHit${SystemClock.uptimeMillis()}"
        fun group(name: String) = groups.createGroup(ProxyGroup(name = name, userOrder = groups.nextOrder() ?: 1L))
            .also { created.add(it) }
        fun node(owner: Long, order: Int, title: String) = ProxyEntity(groupId = owner, userOrder = order.toLong()).apply {
            putBean(ConfigBean().applyDefaultValues().apply { name = title })
        }
        try {
            val source = group("Gesture source")
            val owner = group("Gesture destination")
            val original = nodes.insertAndGetIds(listOf(node(source, 0, "Starting node"))).single()
            // The result is not on the first screen of the unfiltered destination.
            val destination = nodes.insertAndGetIds((0..40).map { node(owner, it, if (it == 40) query else "Other $it") })
            val hit = destination.last()
            DataStore.selectedGroup = source
            DataStore.selectedProxy = original

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(scenario, "source page ready and search opened") { config, page ->
                    page.proxyGroup.id == source && page.adapter?.isPageReady("", false) == true &&
                        config.requireView().findViewById<View>(R.id.native_topbar_search)?.performClick() == true
                }
                await(scenario, "global scope enabled and query entered") { config, _ ->
                    val root = config.requireView() as ViewGroup
                    val search = root.descendants.filterIsInstance<SearchView>().singleOrNull { it.isShown } ?: return@await false
                    val scope = search.descendants.filterIsInstance<TextView>().singleOrNull {
                        it.isShown && it.text == config.getText(R.string.search_scope_group)
                    } ?: return@await false
                    if (!scope.performClick()) return@await false
                    search.setQuery(query, true) // Submit to dismiss the IME, not the search row.
                    true
                }
                lateinit var point: Point
                await(scenario, "cross-group result bound on the source page") { _, page ->
                    val list = page.configurationListView
                    if (page.proxyGroup.id != source || page.adapter?.isPageReady(query, true) != true ||
                        list.isAnimating || page.adapter?.configurationIdList != listOf(hit)) return@await false
                    val title = list.findViewHolderForItemId(hit)?.itemView?.findViewById<TextView>(R.id.profile_name)
                        ?: return@await false
                    if (title.text.toString() != query || !title.isShown || title.width == 0 || title.height == 0) return@await false
                    // Use the title rather than the edit/share controls at the trailing edge.
                    val xy = IntArray(2).also(title::getLocationOnScreen)
                    point = Point(xy[0] + title.width / 2, xy[1] + title.height / 2)
                    true
                }
                assertEquals(original, DataStore.selectedProxy)
                touch(point, longPress)
                if (longPress) {
                    await(scenario, "search closed; owner tab and unfiltered result visible after UP") { config, page ->
                        page.proxyGroup.id == owner && DataStore.selectedGroup == owner &&
                            config.adapter.groupList.getOrNull(config.tabLayout.selectedTabPosition)?.id == owner &&
                            config.requireView().findViewById<View>(R.id.native_topbar_search)?.isShown == true &&
                            page.adapter?.isPageReady("", false) == true && page.adapter?.configurationIdList == destination &&
                            destination.lastIndex in page.layoutManager.findFirstVisibleItemPosition()..page.layoutManager.findLastVisibleItemPosition() &&
                            page.configurationListView.findViewHolderForItemId(hit)?.itemView
                                ?.findViewById<TextView>(R.id.profile_name)?.let { it.isShown && it.text.toString() == query } == true
                    }
                    instrumentation.waitForIdleSync()
                    // A leaked click writes on Dispatchers.Default, beyond main-looper idleness.
                    val until = SystemClock.uptimeMillis() + ViewConfiguration.getDoubleTapTimeout()
                    do {
                        assertEquals("Releasing a held result must not select it", original, DataStore.selectedProxy)
                        SystemClock.sleep(16)
                    } while (SystemClock.uptimeMillis() < until)
                } else {
                    await(scenario, "short tap selected the result without jumping") { _, page ->
                        DataStore.selectedProxy == hit && page.proxyGroup.id == source &&
                            page.adapter?.isPageReady(query, true) == true
                    }
                }
            }
        } finally {
            saved.forEach { (key, value) -> store.putLong(key, value) }
            SagerDatabase.instance.runInTransaction { created.forEach { nodes.deleteByGroup(it); groups.deleteById(it) } }
        }
    }

    private fun touch(point: Point, longPress: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val down = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x.toFloat(), point.y.toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN)
        try {
            if (longPress) SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + ViewConfiguration.getTapTimeout() + 80L)
        } finally {
            send(MotionEvent.ACTION_UP)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, step: String,
        ready: (ConfigurationFragment, ConfigurationFragment.GroupFragment) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        do {
            var done = false
            scenario.onActivity { host ->
                val config = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                    .singleOrNull { it.isResumed && it.view?.isShown == true } ?: return@onActivity
                val page = config.getCurrentGroupFragment() ?: return@onActivity
                if (page.view?.isShown == true && page.adapter != null) done = ready(config, page)
            }
            if (done) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $step")
    }
}
