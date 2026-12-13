package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DurableDeleteManager
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardSwipeDeletionInstrumentedTest {
    @Test fun replacingAnUndoBarCommitsOnlyItsPredecessorAndTimeoutCommitsTheLatest() {
        val commits = java.util.concurrent.CopyOnWriteArrayList<Set<Long>>()
        launchPage(R.id.nav_group) { scenario ->
            lateinit var queue: PendingCardDeletion
            scenario.onActivity { host ->
                queue = PendingCardDeletion(
                    makeSnackbar = { host.snackbar("Queued") }, refresh = {},
                    commit = { ids -> commits.add(ids); ids }, rejected = {}, duration = 2_000,
                )
                queue.stage(10L)
            }
            await(scenario, "replace visible undo") { host ->
                if (undoAction(host)?.isShown != true) return@await false
                assertTrue(commits.isEmpty())
                assertTrue(queue.stage(20L))
                true
            }
            await(scenario, "first commit while second is staged") {
                commits == listOf(setOf(10L)) && queue.count == 1
            }
            await(scenario, "second commit on timeout") { commits.size == 2 }
            assertEquals(listOf(setOf(10L), setOf(20L)), commits.toList())
        }
    }

    @Test fun stoppedVpnPermitsSelectedAndReferencedGroups() = checkGroupProtection(false)

    @Test fun connectedVpnProtectsOnlyTheActualRunningGroup() = withAnimationsEnabled { checkGroupProtection(true) }

    private fun checkGroupProtection(connected: Boolean) {
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val rules = SagerDatabase.rulesDao
        val previousGroup = DataStore.selectedGroup
        val previousNode = DataStore.selectedProxy
        val previousCurrent = DataStore.currentProfile
        val previousState = DataStore.serviceState
        val created = ArrayList<Long>()
        var reference = 0L
        try {
            repeat(3) { created += newGroup("Protection $it") }
            val nodes = created.map(::newNode)
            reference = rules.createRule(RuleEntity(name = "Group swipe reference", outbound = nodes[1]))
            DataStore.selectedGroup = created.first()
            DataStore.selectedProxy = nodes.first()
            launchPage(R.id.nav_group) { scenario ->
                await(scenario, "group screen ready") { host ->
                    !host.pageSlideTransition.isRunning && groupList(host)?.let { position(it, created.last()) >= 0 } == true
                }
                DataStore.currentProfile = if (connected) nodes.last() else nodes.first()
                DataStore.serviceState = if (connected) BaseService.State.Connected else BaseService.State.Stopped
                if (connected) {
                    val id = created.last()
                    val motion = GroupSwipeMotion()
                    val top = swipe(scenario, id, ::groupList, motion)
                    try {
                        await(scenario, "active card returns from swipe") { host ->
                            val card = groupList(host)?.let { holder(it, id) }?.itemView ?: return@await false
                            val message = host.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)
                            card === motion.card && card.translationX == 0f && card.top == top && motion.sawReturn &&
                                message?.text?.toString() == host.getString(R.string.durable_delete_unavailable)
                        }
                    } finally { scenario.onActivity { motion.stop() } }
                }
                for (id in created.take(2)) {
                    swipe(scenario, id, ::groupList, verifyNativeTracking = true)
                    actOnPrompt(scenario, id, ::groupList, { groups.getById(id) != null }, Exit.LEFT, R.id.nav_group)
                    awaitDatabase("group $id deleted") { groups.getById(id) == null }
                }
                assertEquals(0L, rules.getById(reference)?.outbound)
                assertNotEquals(created.first(), DataStore.selectedGroup)
                assertNotEquals(nodes.first(), DataStore.selectedProxy)
                if (connected) {
                    assertNotNull(groups.getById(created.last()))
                    assertNotNull(profiles.getById(nodes.last()))
                    assertEquals(nodes.last(), DataStore.currentProfile)
                    DataStore.serviceState = BaseService.State.Stopping
                    assertFalse(runBlocking { DurableDeleteManager.previewGroupDeletion(created.last()) })
                }
            }
        } finally {
            DataStore.serviceState = previousState
            DataStore.currentProfile = previousCurrent
            DataStore.selectedProxy = previousNode
            DataStore.selectedGroup = previousGroup
            if (reference > 0) rules.deleteById(reference)
            for (id in created) { profiles.deleteByGroup(id); groups.deleteById(id) }
        }
    }

    private enum class Exit { UNDO, LEFT, RIGHT, LEAVE, BACK }

    @Test fun nodeCardRestoresOnlyOnUndo() = checkCard(R.id.nav_configuration)
    @Test fun groupCardRestoresOnlyOnUndo() = checkCard(R.id.nav_group)
    @Test fun routeCardRestoresOnlyOnUndo() = checkCard(R.id.nav_route)

    private fun newGroup(name: String) = SagerDatabase.groupDao.let {
        it.createGroup(ProxyGroup(name = name, userOrder = it.nextOrder() ?: 1L))
    }

    private fun newNode(groupId: Long) = SagerDatabase.proxyDao.addProxy(ProxyEntity(groupId = groupId).putBean(
        SOCKSBean().apply { initializeDefaultValues(); serverAddress = "192.0.2.10"; serverPort = 1080 }
    ))

    private fun groupList(host: MainActivity): RecyclerView? = host.supportFragmentManager.fragments
        .filterIsInstance<GroupFragment>().firstOrNull { it.view != null && !it.isHidden }
        ?.view?.findViewById(R.id.group_list)

    private fun checkCard(page: Int) {
        val previousGroup = DataStore.selectedGroup
        val previousLayout = DataStore.profileLayoutMode
        val nodes = page == R.id.nav_configuration
        val owner = if (nodes) newGroup("Node deletion") else 0L
        val created = ArrayList<Long>()
        try {
            if (nodes) { DataStore.selectedGroup = owner; DataStore.profileLayoutMode = 0 }
            for (exit in Exit.values()) {
                val id = when (page) {
                    R.id.nav_group -> newGroup("Group $exit")
                    R.id.nav_route -> SagerDatabase.rulesDao.createRule(RuleEntity(name = "Route $exit"))
                    else -> newNode(owner)
                }
                created += id
                fun exists() = when (page) {
                    R.id.nav_group -> SagerDatabase.groupDao.getById(id) != null
                    R.id.nav_route -> SagerDatabase.rulesDao.getById(id) != null
                    else -> SagerDatabase.proxyDao.getById(id) != null
                }
                fun list(host: MainActivity): RecyclerView? = when (page) {
                    R.id.nav_group -> groupList(host)
                    R.id.nav_route -> host.supportFragmentManager.fragments.filterIsInstance<RouteFragment>()
                        .firstOrNull { !it.isHidden }?.view?.findViewById(R.id.route_list)
                    else -> host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                        .firstOrNull { !it.isHidden }?.getCurrentGroupFragment()?.view?.findViewById(R.id.configuration_list)
                }
                launchPage(page) { scenario ->
                    if (nodes) await(scenario, "bound node delete button $id") { host ->
                        val recycler = list(host) ?: return@await false
                        val card = holder(recycler, id) as? ConfigurationFragment.GroupFragment.ConfigurationHolder
                            ?: return@await false
                        !card.isWaiting && card.removeButton.isShown && card.removeButton.isEnabled && card.removeButton.performClick()
                    } else swipe(scenario, id, ::list)
                    actOnPrompt(scenario, id, ::list, ::exists, exit, page)
                    if (exit == Exit.UNDO) await(scenario, "same card restored") { host ->
                        list(host)?.let { position(it, id) >= 0 } == true
                    } else awaitDatabase("$page $exit commits $id before scenario closes") { !exists() }
                }
                assertEquals("$page $exit after teardown", exit == Exit.UNDO, exists())
            }
        } finally {
            if (nodes) {
                DataStore.profileLayoutMode = previousLayout
                DataStore.selectedGroup = previousGroup
                SagerDatabase.proxyDao.deleteByGroup(owner)
                SagerDatabase.groupDao.deleteById(owner)
            } else if (page == R.id.nav_route) created.forEach { SagerDatabase.rulesDao.deleteById(it) }
            else created.forEach { SagerDatabase.groupDao.deleteById(it) }
        }
    }

    private fun undoAction(host: MainActivity): View? = host.findViewById(com.google.android.material.R.id.snackbar_action)

    private fun actOnPrompt(scenario: ActivityScenario<MainActivity>, id: Long, list: (MainActivity) -> RecyclerView?,
                            exists: () -> Boolean, exit: Exit, page: Int) {
        await(scenario, "staged card $id with actionable Undo") { host ->
            val recycler = list(host) ?: return@await false
            val action = undoAction(host) ?: return@await false
            if (position(recycler, id) >= 0 || !action.isShown || action.width == 0) return@await false
            val parent = host.findViewById<ViewGroup>(R.id.coordinator)
            val bar = generateSequence(action) { it.parent as? View }.first { it.parent === parent }
            if (bar.translationY != 0f || bar.alpha < 1f || bar.scaleX != 1f) return@await false
            assertTrue("row still live before $exit", exists())
            if (exit == Exit.BACK || exit == Exit.LEAVE) {
                // A finger held on the prompt pauses Material's timeout. Only navigation
                // can settle this deletion, even if the DB assertion waits a few seconds.
                val now = SystemClock.uptimeMillis()
                val bounds = android.graphics.Rect()
                bar.getDrawingRect(bounds)
                parent.offsetDescendantRectToMyCoords(bar, bounds)
                MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0).also {
                    try { parent.dispatchTouchEvent(it) } finally { it.recycle() }
                }
            }
            when (exit) {
                Exit.UNDO -> assertTrue(action.performClick())
                Exit.BACK -> host.onBackPressedDispatcher.onBackPressed()
                Exit.LEAVE -> host.displayFragmentWithId(if (page == R.id.nav_group) R.id.nav_route else R.id.nav_group)
                Exit.LEFT, Exit.RIGHT -> swipePrompt(parent, bar, exit == Exit.RIGHT)
            }
            true
        }
    }

    private fun swipePrompt(parent: ViewGroup, bar: View, right: Boolean) {
        val bounds = android.graphics.Rect()
        bar.getDrawingRect(bounds)
        parent.offsetDescendantRectToMyCoords(bar, bounds)
        val sign = if (right) 1 else -1
        val start = bounds.left + bounds.width() * if (right) .12f else .88f
        val distance = sign * bounds.width() * .76f
        val down = SystemClock.uptimeMillis() - 180
        val originalLeft = bar.left
        for (step in 0..9) {
            val event = when (step) { 0 -> MotionEvent.ACTION_DOWN; 9 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            MotionEvent.obtain(down, down + step * 20L, event, start + distance * step / 9, bounds.exactCenterY(), 0).also {
                try { parent.dispatchTouchEvent(it) } finally { it.recycle() }
            }
            // A blocked direction must fail here even if the bar would later time out.
            if (step == 8) assertTrue("bar follows swipe past the dismiss threshold", sign * (bar.left - originalLeft) > bar.width / 2)
        }
    }

    private fun awaitDatabase(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (!ready()) {
            if (SystemClock.uptimeMillis() >= deadline) fail(description)
            SystemClock.sleep(20)
        }
    }

    private class GroupSwipeMotion {
        lateinit var card: View
            private set
        private lateinit var holder: GroupFragment.GroupHolder
        var sawReturn = false
            private set

        fun track(list: RecyclerView, view: View, rtl: Boolean) {
            card = view
            holder = list.getChildViewHolder(view) as GroupFragment.GroupHolder
            val direction = if (rtl) 1f else -1f
            holder.swipeReturnStarted = { offset -> sawReturn = direction * offset >= card.width * .9f }
        }

        fun stop() { holder.swipeReturnStarted = null }
    }

    private fun swipe(scenario: ActivityScenario<MainActivity>, id: Long, list: (MainActivity) -> RecyclerView?,
                      motion: GroupSwipeMotion? = null, verifyNativeTracking: Boolean = false): Int {
        var top = 0
        await(scenario, "swipeable fixture $id") { host ->
            val recycler = list(host) ?: return@await false
            val position = position(recycler, id)
            if (position < 0 || host.pageSlideTransition.isRunning || recycler.hasPendingAdapterUpdates() ||
                recycler.isLayoutRequested || recycler.scrollState != RecyclerView.SCROLL_STATE_IDLE) return@await false
            val card = holder(recycler, id)?.itemView
            val height = recycler.height
            if (card == null || card.bottom > height || card.top < recycler.paddingTop) {
                (recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                return@await false
            }
            if (!card.isShown || card.width < 48 || recycler.isAnimating) return@await false
            top = card.top
            val y = (card.top + card.bottom) / 2f
            val rtl = recycler.layoutDirection == View.LAYOUT_DIRECTION_RTL
            motion?.track(recycler, card, rtl)
            val start = card.left + card.width * if (rtl) .25f else .75f
            val distance = recycler.width * if (rtl) .75f else -.75f
            val down = SystemClock.uptimeMillis() - 180L
            for (step in 0..9) {
                val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 9 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                val x = start + distance * step / 9f
                MotionEvent.obtain(down, down + step * 20L, action, x, y, 0).also {
                    try { recycler.dispatchTouchEvent(it) } finally { it.recycle() }
                }
                if (verifyNativeTracking && step == 8) {
                    // Draw synchronously before UP, so the active drag is sampled rather
                    // than the release animation. The old 66% cap fails this assertion.
                    val frame = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    try { recycler.draw(Canvas(frame)) } finally { frame.recycle() }
                    assertEquals("card tracks the finger before release", x - start, card.translationX, 1f)
                }
            }
            true
        }
        return top
    }

    private fun withAnimationsEnabled(block: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun settings(command: String) =
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("settings $command"))
                .bufferedReader().use { it.readText().trim() }
        val previous = settings("get global animator_duration_scale").toFloatOrNull()
        try {
            settings("put global animator_duration_scale 1.0")
            block()
        } finally {
            if (previous == null) settings("delete global animator_duration_scale")
            else settings("put global animator_duration_scale $previous")
        }
    }

    private fun position(list: RecyclerView, id: Long): Int {
        val adapter = list.adapter ?: return -1
        return (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == id } ?: -1
    }

    private fun holder(list: RecyclerView, id: Long): RecyclerView.ViewHolder? =
        list.findViewHolderForAdapterPosition(position(list, id))

    private fun launchPage(id: Int, block: (ActivityScenario<MainActivity>) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            if (id != R.id.nav_configuration) scenario.onActivity { it.displayFragmentWithId(id) }
            block(scenario)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, description: String, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        do {
            var match = false
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
            scenario.onActivity { host ->
                try { match = ready(host) } catch (error: Throwable) { failure.set(error) }
            }
            failure.get()?.let { throw it }
            if (match) return
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out: $description")
    }
}
