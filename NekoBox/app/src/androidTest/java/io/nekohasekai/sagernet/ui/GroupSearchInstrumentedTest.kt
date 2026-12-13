package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupSearchInstrumentedTest {
    private fun page(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>().single()

    private fun ActivityScenario<MainActivity>.assertOnActivity(block: (MainActivity) -> Unit) {
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        onActivity { host ->
            try { block(host) } catch (error: Throwable) { failure.set(error) }
        }
        // Preserve failures in JUnit instead of sending them to the app's crash handler.
        failure.get()?.let { throw it }
    }

    @Test fun multiKeywordInputSurvivesRecreateAndExitsViaBackAndClose() {
        allowNotificationPermission()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.assertOnActivity { host ->
                host.displayFragmentWithId(R.id.nav_group)
                host.supportFragmentManager.executePendingTransactions()
                val page = page(host)
                assertTrue(page.toolbar.menu.performIdentifierAction(R.id.action_search_groups, 0))
                val root = page.requireView()
                assertEquals(View.GONE, page.toolbar.visibility)
                val search = root.findViewById<SearchView>(R.id.group_search_input)
                search.setQuery("alpha|beta", false)
                assertTrue("Recreate with a focused query", search.hasFocus())
            }
            scenario.recreate()
            scenario.assertOnActivity { host ->
                val root = page(host).requireView()
                assertEquals(View.VISIBLE, root.findViewById<View>(R.id.group_search_row).visibility)
                val search = root.findViewById<SearchView>(R.id.group_search_input)
                assertEquals("alpha|beta", search.query.toString())
                assertFalse("State restoration must not refocus the query", search.hasFocus())
                assertTrue("The restored field must accept explicit focus", search.requestFocus())
                search.setQuery("[.*]", false)
            }
            scenario.recreate()
            scenario.assertOnActivity { host ->
                val search = search(page(host))
                assertEquals("[.*]", search.query.toString())
                assertFalse("A second recreation must also leave the query unfocused", search.hasFocus())
                host.onBackPressedDispatcher.onBackPressed()
            }
            awaitClosed(scenario)
            scenario.assertOnActivity { host ->
                val page = page(host)
                assertTrue(page.toolbar.menu.performIdentifierAction(R.id.action_search_groups, 0))
                val root = page.requireView()
                assertEquals("", root.findViewById<SearchView>(R.id.group_search_input).query.toString())
                assertTrue(root.findViewById<View>(R.id.group_search_close).performClick())
            }
            awaitClosed(scenario)
        }
    }

    @Test fun manyCardsStayInBoundsAcrossSearchCloseScrollAndNavigation() {
        allowNotificationPermission()
        val dao = SagerDatabase.groupDao
        val key = "geom${SystemClock.uptimeMillis()}"
        val alpha = "ikuuu-$key"
        val beta = "flower-$key"
        val fixtures = mutableListOf<ProxyGroup>()
        try {
            val start = dao.nextOrder() ?: 1L
            repeat(36) { index ->
                val prefix = when (index % 3) {
                    0 -> alpha
                    1 -> beta
                    else -> "other-$key"
                }
                val group = ProxyGroup(userOrder = start + index, name = "$prefix-$index")
                group.id = dao.createGroup(group)
                fixtures += group
            }
            val alphaIds = fixtures.filterIndexed { i, _ -> i % 3 == 0 }.map { it.id }
            val betaIds = fixtures.filterIndexed { i, _ -> i % 3 == 1 }.map { it.id }
            val fixtureIds = fixtures.map { it.id }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.displayFragmentWithId(R.id.nav_group) }
                fun normalList(step: String) = awaitList(scenario, step) { page ->
                    page.toolbar.visibility == View.VISIBLE && page.groupAdapter.groupList.map { it.id }
                        .filter { it in fixtureIds } == fixtureIds
                }
                fun results(step: String, ids: List<Long>, headings: Int = 0) = awaitList(scenario, step) { page ->
                    page.groupAdapter.groupList.map { it.id } == ids &&
                        page.groupAdapter.itemCount == ids.size + headings
                }
                normalList("open groups from configuration")
                repeat(3) { cycle ->
                    scenario.onActivity { host ->
                        val page = page(host)
                        val position = page.groupAdapter.groupList.indexOfFirst { it.id == fixtureIds[6 + cycle] }
                        assertTrue(position >= 0)
                        page.layoutManager.scrollToPositionWithOffset(position, -7)
                    }
                    normalList("seek into the cards #$cycle")
                    lateinit var anchor: Pair<Long, Int>
                    scenario.onActivity { host ->
                        val page = page(host)
                        page.groupListView.scrollBy(0, page.groupListView.height / 3)
                        anchor = topAnchor(page)
                        assertTrue("Expected a middle fixture as anchor", anchor.first in fixtureIds)
                        assertTrue(page.toolbar.menu.performIdentifierAction(R.id.action_search_groups, 0))
                        search(page).setQuery("$alpha|$beta", false)
                    }
                    results("two result sections #$cycle", alphaIds + betaIds, headings = 2)
                    scenario.onActivity { host ->
                        val page = page(host)
                        if (cycle % 2 == 0) {
                            // Keep the first few flower results visible as the preceding section disappears.
                            val position = (0 until page.groupAdapter.itemCount).first { page.groupAdapter.getItemId(it) == betaIds.first() }
                            page.layoutManager.scrollToPositionWithOffset(position, page.groupListView.height / 3)
                        }
                    }
                    results("positioned within the filtered list #$cycle", alphaIds + betaIds, headings = 2)
                    scenario.onActivity { host -> search(page(host)).setQuery(beta, false) }
                    results("remove a section, keep its neighbors #$cycle", betaIds)
                    scenario.onActivity { host ->
                        val page = page(host)
                        page.groupListView.scrollBy(0, page.groupListView.height)
                        search(page).setQuery(alpha, false)
                    }
                    results("filter ikuuu after scrolling #$cycle", alphaIds)
                    scenario.onActivity { host ->
                        val page = page(host)
                        if (cycle == 1) {
                            // Replace an in-flight query and close immediately, without waiting for a frame.
                            search(page).setQuery("$beta|$alpha", false)
                            host.onBackPressedDispatcher.onBackPressed()
                        } else {
                            assertTrue(page.requireView().findViewById<View>(R.id.group_search_close).performClick())
                        }
                    }
                    normalList("restored normal list #$cycle")
                    scenario.onActivity { host -> assertEquals("Restored scroll anchor #$cycle", anchor, topAnchor(page(host))) }
                    scenario.onActivity { host ->
                        val page = page(host)
                        page.groupListView.scrollBy(0, page.groupListView.height)
                    }
                    normalList("scroll recycled normal cards #$cycle")
                }
                scenario.onActivity { it.displayFragmentWithId(R.id.nav_configuration) }
                scenario.onActivity {
                    it.supportFragmentManager.executePendingTransactions()
                    it.displayFragmentWithId(R.id.nav_group)
                }
                normalList("return to groups after navigating away")
            }
        } finally {
            dao.deleteGroup(fixtures)
        }
    }

    @Test fun pendingMoveAndCancellationUseOffsetsNotLayoutCoordinates() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val item = View(instrumentation.targetContext).apply { layout(24, 160, 344, 250) }
            val holder = object : RecyclerView.ViewHolder(item) {}
            val animator = GroupSearchAnimator({ true }, { true }, { true })
            assertTrue(animator.animateMove(holder, 24, 240, 24, 160))
            assertEquals(0f, item.translationX, .01f)
            assertEquals(80f, item.translationY, .01f)
            assertEquals(240f, item.y, .01f)
            animator.endAnimations() // Cancel even if RecyclerView has not started the batch.
            assertFalse(animator.isRunning)
            assertEquals(0f, item.translationX, .01f)
            assertEquals(0f, item.translationY, .01f)
            assertEquals(24f, item.x, .01f)
            assertEquals(160f, item.y, .01f)
            assertEquals(1f, item.alpha, .01f)
            assertEquals(1f, item.scaleX, .01f)
            assertEquals(1f, item.scaleY, .01f)
        }
    }

    private fun search(page: GroupFragment) = page.requireView().findViewById<SearchView>(R.id.group_search_input)

    private fun topAnchor(page: GroupFragment): Pair<Long, Int> {
        val layout = page.layoutManager
        val position = layout.findFirstVisibleItemPosition()
        val child = checkNotNull(layout.findViewByPosition(position))
        val bounds = Rect()
        layout.getDecoratedBoundsWithMargins(child, bounds)
        return page.groupAdapter.getItemId(position) to bounds.top - page.groupListView.paddingTop
    }

    private fun awaitList(scenario: ActivityScenario<MainActivity>, step: String, expected: (GroupFragment) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        do {
            var settled = false
            scenario.onActivity { host ->
                val page = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>()
                    .singleOrNull { it.view != null && it.isResumed && !it.isHidden } ?: return@onActivity
                val root = page.requireView()
                val list = page.groupListView
                val row = root.findViewById<View>(R.id.group_search_row)
                if (!list.isShown || !list.isLaidOut || list.isLayoutRequested || root.isLayoutRequested ||
                    host.pageSlideTransition.isRunning || root.translationX != 0f ||
                    list.hasPendingAdapterUpdates() || list.isAnimating || list.scrollState != RecyclerView.SCROLL_STATE_IDLE ||
                    page.groupAdapter.isSearching || page.groupAdapter.itemCount == 0 ||
                    (page.toolbar.visibility == View.VISIBLE && row.visibility != View.GONE) || !expected(page)) return@onActivity
                assertListGeometry(step, page)
                settled = true
            }
            if (settled) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Group list did not settle: $step")
    }

    private fun assertListGeometry(step: String, page: GroupFragment) {
        val list = page.groupListView
        val layout = page.layoutManager
        assertEquals("$step: list translationX", 0f, list.translationX, .01f)
        assertEquals("$step: list translationY", 0f, list.translationY, .01f)
        assertTrue("$step: only ${layout.childCount} rows laid out", layout.childCount >= 2)
        val viewportBottom = list.height - list.paddingBottom
        val visual = Rect()
        val outer = Rect()
        var lastPosition: Int? = null
        var lastOuterBottom = 0
        repeat(layout.childCount) { index ->
            val child = checkNotNull(layout.getChildAt(index))
            val holder = list.getChildViewHolder(child)
            val position = holder.bindingAdapterPosition
            val label = "$step: row $position (id=${holder.itemId})"
            assertTrue("$label invalid position", position in 0 until page.groupAdapter.itemCount)
            assertEquals("$label stable ID mismatch", page.groupAdapter.getItemId(position), holder.itemId)
            assertEquals("$label translationX", 0f, child.translationX, .01f)
            assertEquals("$label translationY", 0f, child.translationY, .01f)
            assertEquals("$label scaleX", 1f, child.scaleX, .01f)
            assertEquals("$label scaleY", 1f, child.scaleY, .01f)
            assertEquals("$label alpha", 1f, child.alpha, .01f)
            layout.getTransformedBoundingBox(child, false, visual)
            assertEquals("$label transformed bounds", Rect(child.left, child.top, child.right, child.bottom), visual)
            layout.getDecoratedBoundsWithMargins(child, outer)
            assertEquals("$label left edge", list.paddingLeft, outer.left)
            assertEquals("$label right edge", list.width - list.paddingRight, outer.right)
            assertTrue("$label empty bounds: $visual", visual.width() > 0 && visual.height() > 0)
            if (lastPosition == null) {
                assertTrue("$label blank space above first attached row", outer.top <= list.paddingTop)
            } else {
                assertEquals("$label missing adapter position", lastPosition!! + 1, position)
                assertEquals("$label unexpected vertical gap/overlap", lastOuterBottom, outer.top)
            }
            lastPosition = position
            lastOuterBottom = outer.bottom
        }
        if (list.canScrollVertically(1)) {
            assertTrue("$step: blank space below last attached row", lastOuterBottom >= viewportBottom)
        }
    }

    private fun allowNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
    }

    private fun awaitClosed(scenario: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            var closed = false
            scenario.onActivity { host ->
                val page = page(host)
                closed = page.toolbar.visibility == View.VISIBLE &&
                    page.requireView().findViewById<View>(R.id.group_search_row).visibility == View.GONE
            }
            if (closed) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Group toolbar did not return after closing search")
    }
}
