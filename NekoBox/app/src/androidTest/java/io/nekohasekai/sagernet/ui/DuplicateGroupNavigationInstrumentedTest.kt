package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DuplicateGroupNavigationInstrumentedTest {
    @Test fun scanAndRescanReplaceTheEntireResultRow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var review: DuplicateGroupReviewViews
            lateinit var root: android.widget.LinearLayout
            fun render(result: DuplicateGroupSession.Result) = review.render(
                DuplicateGroupSession.State(result = result, showResults = true), false,
            )
            scenario.onActivity { host ->
                root = android.widget.LinearLayout(host).apply { orientation = android.widget.LinearLayout.VERTICAL }
                val appBar = android.widget.FrameLayout(host)
                val toolbar = androidx.appcompat.widget.Toolbar(host)
                appBar.addView(toolbar, -1, 56)
                root.addView(appBar, -1, 56)
                val listPanel = android.widget.FrameLayout(host)
                val list = RecyclerView(host)
                listPanel.addView(list)
                root.addView(listPanel, -1, 360)
                host.findViewById<android.widget.FrameLayout>(android.R.id.content).addView(root)
                review = DuplicateGroupReviewViews(list, toolbar, host.duplicateGroupSession, { error("No detail in this fixture") }) {}
                render(DuplicateGroupSession.Result.Scanning)
                assertFalse(root.findViewById<View>(R.id.duplicate_group_rescan).isShown)
            }
            await(scenario, "initial scanning message layout") {
                root.findViewById<View>(R.id.duplicate_group_status).isLaidOut
            }
            scenario.onActivity { render(DuplicateGroupSession.Result.Ready(emptyList())) }
            val buttonBounds = Rect()
            await(scenario, "completed empty result capsule") {
                val button = root.findViewById<View>(R.id.duplicate_group_rescan)
                button.isShown && !root.isLayoutRequested && button.getGlobalVisibleRect(buttonBounds)
            }
            scenario.onActivity {
                val button = root.findViewById<View>(R.id.duplicate_group_rescan)
                val messages = ArrayList<View>()
                root.findViewsWithText(messages, root.context.getText(R.string.duplicate_group_empty),
                    View.FIND_VIEWS_WITH_TEXT)
                val message = messages.single { it.isShown }
                val bounds = Rect()
                assertTrue(message.getGlobalVisibleRect(bounds))
                assertTrue(button.getGlobalVisibleRect(buttonBounds))
                assertTrue("Rescan must be below, not beside, the empty message", buttonBounds.top > bounds.bottom)
                assertTrue("Rescan must be centered under the message", kotlin.math.abs(buttonBounds.centerX() - bounds.centerX()) <= 1)
                render(DuplicateGroupSession.Result.Scanning)
                assertFalse(root.findViewById<View>(R.id.duplicate_group_rescan).isClickable)
            }
            await(scenario, "rescan hides the entire result row") {
                !root.findViewById<View>(R.id.duplicate_group_rescan).isShown
            }
            scenario.onActivity { review.close() }
        }
    }

    @Test fun poppingDetailRetainsItsLiveAdapterUntilThePaneSettles() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val match = DuplicateGroupScanner.Match(
                DuplicateGroupScanner.Member(1, "Primary", 2),
                listOf(DuplicateGroupScanner.Member(2, "Duplicate", 1)),
            )
            val summaries = DuplicateGroupSession.State(
                result = DuplicateGroupSession.Result.Ready(listOf(match)), showResults = true,
            )
            val detail = summaries.copy(detail = match)
            lateinit var review: DuplicateGroupReviewViews
            lateinit var summaryList: RecyclerView
            lateinit var adapter: RecyclerView.Adapter<*>
            scenario.onActivity { host ->
                val root = android.widget.LinearLayout(host).apply { orientation = android.widget.LinearLayout.VERTICAL }
                val appBar = android.widget.FrameLayout(host)
                val toolbar = androidx.appcompat.widget.Toolbar(host)
                appBar.addView(toolbar, -1, 56)
                root.addView(appBar, -1, 56)
                val listPane = android.widget.FrameLayout(host)
                val list = RecyclerView(host)
                listPane.addView(list, -1, -1)
                root.addView(listPane, -1, 360)
                host.findViewById<ViewGroup>(android.R.id.content).addView(root)
                review = DuplicateGroupReviewViews(list, toolbar, host.duplicateGroupSession, {
                    object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                        override fun getItemCount() = 1
                        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder =
                            object : RecyclerView.ViewHolder(TextView(parent.context)) {}
                        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                            (holder.itemView as TextView).text = "Detail row"
                        }
                    }
                }) {}
                review.render(detail, searchOpen = false)
                adapter = requireNotNull(review.detailList.adapter)
                summaryList = root.findViewById(R.id.duplicate_group_result_list)
            }
            await(scenario, "mounted detail card") { review.detailList.childCount == 1 }
            scenario.onActivity { host ->
                review.render(summaries, searchOpen = false)
                if (host.pageTransitionDurationMs() > 0) {
                    assertTrue(review.isTransitionRunning)
                    assertSame(adapter, review.detailList.adapter)
                    assertTrue(review.detailList.isShown)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                        review.detailList.importantForAccessibility)
                    assertEquals(0f, summaryList.translationX, 0f)
                    assertEquals(UiPageMotion.MIN_SCALE, summaryList.scaleX, .001f)
                    assertEquals(0f, summaryList.alpha, .001f)
                }
            }
            await(scenario, "detail transition settled and adapter detached") {
                review.detailList.adapter == null && summaryList.isShown && summaryList.alpha == 1f
            }
            scenario.onActivity {
                assertFalse(review.detailList.isShown)
                assertEquals(0f, review.detailList.translationX, 0f)
                assertEquals(1f, summaryList.alpha, 0f)
                assertEquals(1f, summaryList.scaleX, 0f)
                // Settle an interrupted exit before opening detail again. A stale end callback
                // must never detach the newly installed adapter.
                review.render(detail, searchOpen = false)
                review.finishMotion()
                review.render(summaries, searchOpen = false)
                review.render(detail, searchOpen = false)
                review.finishMotion()
                assertTrue(review.detailList.isShown)
                assertNotSame(adapter, review.detailList.adapter)
                assertNotNull(review.detailList.adapter)
                review.close()
                assertNull(review.detailList.adapter)
            }
        }
    }

    @Test fun batchExitAndUndoDrawCardFramesBeforeSettling() = verifyRemovalFrames(rapidUndo = false)
    @Test fun immediateUndoCannotSupersedeTheLastRemovalDiff() = verifyRemovalFrames(rapidUndo = true)

    private fun verifyRemovalFrames(rapidUndo: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val matches = List(if (rapidUndo) 1 else 2) { i ->
            DuplicateGroupScanner.Match(DuplicateGroupScanner.Member(i + 10L, "Primary $i", 2),
                listOf(DuplicateGroupScanner.Member(i + 20L, "Copy $i", 1)))
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var review: DuplicateGroupReviewViews
            lateinit var list: RecyclerView
            lateinit var status: View
            fun render(rows: List<DuplicateGroupScanner.Match>, deleting: Boolean = false) = review.render(
                DuplicateGroupSession.State(result = DuplicateGroupSession.Result.Ready(rows),
                    showResults = true, deleting = deleting), false,
            )
            scenario.onActivity { host ->
                val root = android.widget.LinearLayout(host).apply { orientation = android.widget.LinearLayout.VERTICAL }
                val toolbar = androidx.appcompat.widget.Toolbar(host)
                root.addView(android.widget.FrameLayout(host).apply { addView(toolbar) }, -1, 56)
                val normal = RecyclerView(host)
                root.addView(android.widget.FrameLayout(host).apply { addView(normal) }, -1, -1)
                host.findViewById<ViewGroup>(android.R.id.content).addView(root)
                review = DuplicateGroupReviewViews(normal, toolbar, host.duplicateGroupSession, { error("No detail") }) {}
                list = root.findViewById(R.id.duplicate_group_result_list)
                status = root.findViewById(R.id.duplicate_group_status)
                render(matches)
            }
            await(scenario, "all starting cards laid out") {
                list.childCount == matches.size && !list.isAnimating && !list.hasPendingAdapterUpdates()
            }
            // Disappearing holders are hidden from adapter-position lookups but remain actual
            // RecyclerView children. Sample both their axes and opacity before each draw.
            val exits = mutableSetOf<Long>()
            val entries = mutableSetOf<Long>()
            var sawEmpty = false
            val listener = android.view.ViewTreeObserver.OnPreDrawListener {
                if (status.isShown) sawEmpty = true
                if (list.isShown) for (i in 0 until list.childCount) {
                    val card = list.getChildAt(i)
                    val holder = list.getChildViewHolder(card)
                    if (card.alpha > 0f && card.alpha < 1f && card.scaleX < 1f && card.scaleY == card.scaleX) {
                        if (holder.bindingAdapterPosition == RecyclerView.NO_POSITION) exits += holder.itemId
                        else entries += holder.itemId
                    }
                }
                true
            }
            try {
                scenario.onActivity {
                    list.viewTreeObserver.addOnPreDrawListener(listener)
                    render(matches, deleting = true)
                    render(emptyList())
                    if (rapidUndo) render(matches)
                }
                if (!rapidUndo) {
                    await(scenario, "last card exit settles into empty result") { status.isShown && list.childCount == 0 }
                    scenario.onActivity { render(matches) }
                }
                await(scenario, "restored cards fully settled") {
                    list.isShown && list.childCount == matches.size && !list.isAnimating &&
                        !list.hasPendingAdapterUpdates() && matches.all { match ->
                            val card = list.findViewHolderForItemId(match.primary.id)?.itemView
                            card != null && card.alpha == 1f && card.scaleX == 1f && card.scaleY == 1f &&
                                card.findViewById<View>(R.id.duplicate_group_delete).isEnabled
                        } && (!rapidUndo || !it.pageMotionEnabled() || entries.isNotEmpty())
                }
                scenario.onActivity { host ->
                    val ids = matches.mapTo(mutableSetOf()) { it.primary.id }
                    if (host.pageMotionEnabled()) {
                        assertEquals("All committed removals must shrink and fade", ids, exits)
                        assertEquals("Each restored card must grow and fade in", ids, entries)
                        if (rapidUndo) assertFalse("Stale empty pane flashed over Undo", sawEmpty)
                    } else {
                        assertTrue(exits.isEmpty() && entries.isEmpty())
                    }
                }
            } finally {
                scenario.onActivity { list.viewTreeObserver.removeOnPreDrawListener(listener); review.close() }
            }
        }
    }

    private data class Family(val primary: Long, val copies: List<Long>) {
        val all get() = listOf(primary) + copies
    }

    @Test fun confirmedSingleDeleteAndSnackbarUndoKeepOtherCardsMounted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val previous = DataStore.selectedGroup
        val prefix = "UndoMotion-${SystemClock.elapsedRealtimeNanos()}"
        val created = mutableListOf<Long>()
        try {
            var order = groups.nextOrder() ?: 1L
            val families = List(2) { family ->
                fun group(count: Int): Long {
                    val id = groups.createGroup(ProxyGroup(name = "$prefix/$family/$count", userOrder = order++))
                    created += id
                    profiles.insert(List(count) { i -> ProxyEntity(groupId = id, userOrder = i + 1L)
                        .putBean(SOCKSBean().applyDefaultValues().apply {
                            serverAddress = "192.0.2.${family + 1}"; serverPort = 11000 + i; username = prefix
                        }) })
                    return id
                }
                Family(group(2), listOf(group(1)))
            }
            DataStore.selectedGroup = families[0].primary
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { assertTrue(it.displayFragmentWithId(R.id.nav_group)) }
                await(scenario, "ordinary Groups toolbar") { findGroups(it)?.view?.isShown == true && !it.pageSlideTransition.isRunning }
                scenario.onActivity { findGroups(it)!!.toolbar.menu.performIdentifierAction(R.id.action_duplicate_group_scan, 0) }
                val id = families[0].primary
                val retained = families[1].primary
                clickRowControl(scenario, R.id.duplicate_group_result_list, id, R.id.duplicate_group_delete, "delete one family")
                lateinit var list: RecyclerView
                var rescannedViaStatus = false
                var removedRetained = false
                val observer = object : RecyclerView.AdapterDataObserver() {
                    override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                        val adapter = list.adapter!!
                        if ((0 until adapter.itemCount).none { adapter.getItemId(it) == retained }) removedRetained = true
                    }
                }
                scenario.onActivity { host ->
                    val page = findGroups(host)!!
                    list = page.requireView().findViewById(R.id.duplicate_group_result_list)
                    list.adapter!!.registerAdapterDataObserver(observer)
                    page.duplicateDeleteConfirmation!!.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                }
                val copy = families[0].copies.single()
                await(scenario, "durable delete Snackbar") { host ->
                    host.findViewById<View>(com.google.android.material.R.id.snackbar_action)?.isShown == true &&
                        (host.duplicateGroupSession.state.value.result as? DuplicateGroupSession.Result.Ready)
                            ?.matches?.none { it.primary.id == id } == true
                }
                assertNull(groups.getById(copy))
                scenario.onActivity { host -> assertTrue(host.findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()) }
                await(scenario, "same family restored to the mounted result list") { host ->
                    if (!list.isShown || host.duplicateGroupSession.state.value.result == DuplicateGroupSession.Result.Scanning) rescannedViaStatus = true
                    (host.duplicateGroupSession.state.value.result as? DuplicateGroupSession.Result.Ready)
                        ?.matches?.any { it.primary.id == id && it.duplicates.singleOrNull()?.id == copy } == true &&
                        (0 until list.adapter!!.itemCount).any { list.adapter!!.getItemId(it) == id } &&
                        !list.hasPendingAdapterUpdates() && !list.isAnimating
                }
                scenario.onActivity { list.adapter!!.unregisterAdapterDataObserver(observer) }
                assertFalse("Undo must not hide the list behind Scanning", rescannedViaStatus)
                assertFalse("Undo must not delete and re-add the unaffected row", removedRetained)
                assertNotNull(groups.getById(copy))
            }
        } finally {
            DataStore.selectedGroup = previous
            created.forEach { profiles.deleteByGroup(it); groups.deleteById(it) }
        }
    }

    @Test fun tenFamiliesStayLockedAcrossTwelveRoundTripsAndRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val previous = DataStore.selectedGroup
        val selectedNode = DataStore.selectedProxy
        val prefix = "DuplicateReview-${SystemClock.elapsedRealtimeNanos()}"
        val created = ArrayList<Long>()
        try {
            var order = groups.nextOrder() ?: 1L
            fun group(name: String, family: Int, count: Int): Long {
                val id = groups.createGroup(ProxyGroup(name = name, userOrder = order++))
                created += id
                profiles.insert(List(count) { node ->
                    ProxyEntity(groupId = id, userOrder = node + 1L).putBean(SOCKSBean().applyDefaultValues().apply {
                        this.name = "$name/node-$node"
                        serverAddress = "192.0.2.${family + 20}"
                        serverPort = 12000 + node
                        username = prefix
                    })
                })
                return id
            }
            val families = List(10) { family ->
                val count = family + 3
                val name = "$prefix/$family/main"
                val primary = group(name, family, count)
                val copies = List(5 + family % 2) { "$prefix/$family/copy-$it" }
                Family(primary, copies.map { group(it, family, count - 1) })
            }
            assertEquals(65, created.size)
            val nodeCounts = created.associateWith(profiles::countByGroup)
            DataStore.selectedGroup = families.first().primary
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { assertTrue(it.displayFragmentWithId(R.id.nav_group)) }
                await(scenario, "normal Groups list") { host ->
                    val page = findGroups(host) ?: return@await false
                    page.view?.isShown == true && page.groupAdapter.hasSnapshot && !host.pageSlideTransition.isRunning
                }
                scenario.onActivity {
                    assertTrue(findGroups(it)!!.toolbar.menu.performIdentifierAction(R.id.action_duplicate_group_scan, 0))
                }
                lateinit var initial: DuplicateGroupSession.Result.Ready
                await(scenario, "scan results in the Groups page") { host ->
                    val view = findGroups(host)?.view ?: return@await false
                    val ready = host.duplicateGroupSession.state.value.result as? DuplicateGroupSession.Result.Ready
                        ?: return@await false
                    if (view.findViewById<RecyclerView>(R.id.duplicate_group_result_list)?.isShown != true) return@await false
                    initial = ready
                    for (family in families) {
                        val match = ready.matches.single { it.primary.id == family.primary }
                        assertEquals(family.copies, match.duplicates.map { it.id })
                    }
                    true
                }
                val route = listOf(9, 0, 8, 1, 7, 2, 6, 3, 5, 4, 9, 2)
                route.forEachIndexed { step, familyIndex ->
                    val family = families[familyIndex]
                    clickRowControl(scenario, R.id.duplicate_group_result_list, family.primary,
                        R.id.duplicate_group_edit, "round $step result")
                    awaitDetail(scenario, family, initial)
                    val copy = (step * 3 + 1) % family.copies.size
                    clickRowControl(scenario, R.id.duplicate_group_detail_list, family.copies[copy],
                        R.id.group_jump, "round $step detail")
                    awaitBrowse(scenario, family, family.copies[copy], initial)
                    if (step == 0) {
                        scenario.onActivity { host ->
                            val page = requireNotNull(findConfig(host))
                            val tab = requireNotNull(page.tabLayout.getTabAt(page.groupPager.currentItem)).view
                            if (Build.VERSION.SDK_INT >= 26) assertNull(tab.tooltipText)
                            assertTrue(tab.performLongClick())
                        }
                        await(scenario, "quick group menu after original YAML lookup") { host ->
                            val popup = findConfig(host)?.tabGroupPopup ?: return@await false
                            if (!popup.isShowing) return@await false
                            val menuLabels = arrayListOf<View>()
                            popup.contentView.findViewsWithText(menuLabels, host.getText(R.string.configuration_edit_group),
                                View.FIND_VIEWS_WITH_TEXT)
                            if (menuLabels.isEmpty()) return@await false
                            popup.cancelImmediately()
                            true
                        }
                    }
                    scenario.onActivity { host ->
                        assertTrue(findConfig(host)!!.requireView().findViewById<View>(R.id.native_topbar_jump).performClick())
                    }
                    awaitBrowse(scenario, family, family.primary, initial)
                    if (step == 3) {
                        scenario.recreate()
                        awaitBrowse(scenario, family, family.primary, initial)
                    }
                    scenario.onActivity { host ->
                        if (step % 2 == 0) clickBack(host, findConfig(host)!!)
                        else host.onBackPressedDispatcher.onBackPressed()
                    }
                    awaitDetail(scenario, family, initial)
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    await(scenario, "same scan result after round trip $step") { host ->
                        val page = findGroups(host) ?: return@await false
                        val list = page.view?.findViewById<RecyclerView>(R.id.duplicate_group_result_list)
                        if (list?.isShown != true || list.alpha != 1f || page.isDuplicateReviewTransitionRunning ||
                            host.pageSlideTransition.isRunning) return@await false
                        assertSame(initial, host.duplicateGroupSession.state.value.result)
                        assertNull(host.duplicateGroupSession.state.value.detail)
                        assertEquals(families.first().primary, DataStore.selectedGroup)
                        true
                    }
                }
                scenario.onActivity { host ->
                    val toolbar = checkNotNull(findGroups(host)?.duplicateReviewToolbar)
                    assertEquals(1, toolbar.menu.size())
                    assertTrue(toolbar.menu.findItem(R.id.action_duplicate_group_delete_all).isVisible)
                    clickBack(host, requireNotNull(findGroups(host)))
                }
                await(scenario, "exit restores the ordinary Groups page") { host ->
                    val page = findGroups(host) ?: return@await false
                    page.view?.findViewById<RecyclerView>(R.id.duplicate_group_result_list)?.isShown != true &&
                        page.toolbar.menu.findItem(R.id.action_duplicate_group_scan) != null
                }
            }
            assertEquals(selectedNode, DataStore.selectedProxy)
            assertEquals(nodeCounts, created.associateWith(profiles::countByGroup))
        } finally {
            DataStore.selectedGroup = previous
            created.forEach { id -> profiles.deleteByGroup(id); groups.deleteById(id) }
        }
    }

    private fun findGroups(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>().singleOrNull()
    private fun findConfig(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>().singleOrNull()

    private fun clickBack(host: MainActivity, page: ToolbarFragment) {
        val description = host.getText(R.string.duplicate_group_back)
        val root = page.requireView()
        val matches = ArrayList<View>()
        root.findViewsWithText(matches, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue(matches.first { it.isShown && it.isClickable }.performClick())
    }

    private fun awaitDetail(scenario: ActivityScenario<MainActivity>, family: Family, initial: DuplicateGroupSession.Result.Ready) {
        await(scenario, "detail for ${family.primary}") { host ->
            val page = findGroups(host) ?: return@await false
            val list = page.view?.findViewById<RecyclerView>(R.id.duplicate_group_detail_list) ?: return@await false
            if (!list.isShown || list.alpha != 1f || page.isDuplicateReviewTransitionRunning ||
                host.pageSlideTransition.isRunning) return@await false
            val state = host.duplicateGroupSession.state.value
            if (!state.showResults || host.duplicateGroupSession.pendingResultReturn ||
                state.detail?.primary?.id != family.primary) return@await false
            assertSame(initial, state.result)
            assertNull(state.browse)
            assertFalse(host.binding.vpnControlBar.isShown)
            val card = (0 until list.childCount).asSequence().map(list::getChildAt)
                .firstOrNull { it?.findViewById<View>(R.id.group_jump)?.isShown == true } ?: return@await false
            assertTrue(card.findViewById<View>(R.id.edit).isShown)
            assertTrue(card.findViewById<View>(R.id.options).isShown)
            true
        }
    }

    private fun awaitBrowse(scenario: ActivityScenario<MainActivity>, family: Family, id: Long,
                            initial: DuplicateGroupSession.Result.Ready) {
        await(scenario, "locked configuration group $id") { host ->
            val page = findConfig(host) ?: return@await false
            if (page.view?.isShown != true || host.pageSlideTransition.isRunning ||
                !page.isDuplicateGroupSettled(id)) return@await false
            val group = page.getCurrentGroupFragment() ?: return@await false
            if (group.adapter == null) return@await false
            val list = group.view?.findViewById<RecyclerView>(R.id.configuration_list) ?: return@await false
            val node = (0 until list.childCount).asSequence().map(list::getChildAt)
                .filterNotNull().firstOrNull { it.isShown &&
                    !it.findViewById<TextView>(R.id.profile_name)?.text.isNullOrBlank() } ?: return@await false
            val state = host.duplicateGroupSession.state.value
            assertSame(initial, state.result)
            assertEquals(family.all, page.adapter.groupList.map { it.id })
            assertEquals(family.all.size, page.tabLayout.tabCount)
            assertFalse(host.binding.vpnControlBar.isShown)
            assertFalse(page.requireView().findViewById<View>(R.id.native_topbar_add).isEnabled)
            val more = page.requireView().findViewById<View>(R.id.native_topbar_more)
            assertTrue(more.isShown && more.isEnabled && more.isClickable)
            if (DataStore.profileLayoutMode == 1) {
                assertTrue(node.findViewById<View>(R.id.double_column_menu).isShown)
            } else {
                assertTrue(node.findViewById<View>(R.id.edit).isShown)
                assertTrue(node.findViewById<View>(R.id.remove).isShown)
                assertTrue(node.findViewById<View>(R.id.share).isShown)
            }
            assertFalse(node.isClickable)
            assertFalse(node.performClick())
            true
        }
    }

    private fun clickRowControl(
        scenario: ActivityScenario<MainActivity>, listId: Int, groupId: Long, control: Int, step: String,
    ) {
        var positionedList: RecyclerView? = null
        var positionedAdapter: RecyclerView.Adapter<*>? = null
        var positionedAt = RecyclerView.NO_POSITION
        var observed = "list not mounted"
        var point: Point? = null
        await(scenario, "$step group $groupId", { observed }) { host ->
            val page = findGroups(host)
            val list = page?.view?.findViewById<RecyclerView>(listId)
            if (page == null || list == null) {
                observed = "list not mounted"
                return@await false
            }
            val adapter = list.adapter
            val layout = list.layoutManager as LinearLayoutManager
            val pending = list.isLayoutRequested || list.hasPendingAdapterUpdates()
            val pageMoving = host.pageSlideTransition.isRunning
            val paneMoving = page.isDuplicateReviewTransitionRunning
            observed = "shown=${list.isShown}, size=${list.width}x${list.height}, alpha=${list.alpha}, " +
                "pending=$pending, pageMoving=$pageMoving, paneMoving=$paneMoving, scale=${list.scaleX}, " +
                "items=${adapter?.itemCount}, visible=${layout.findFirstVisibleItemPosition()}..${layout.findLastVisibleItemPosition()}"
            // Fade-in reaches full alpha early; real touches are still intercepted until settlement.
            if (adapter == null || !list.isShown || !list.isLaidOut || pending || pageMoving || paneMoving || list.alpha != 1f) {
                return@await false
            }
            assertTrue("Review lists must expose stable group IDs", adapter.hasStableIds())
            val position = (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == groupId }
                ?: return@await false
            val holder = list.findViewHolderForItemId(groupId)
            val button = holder?.itemView?.findViewById<View>(control)
            val visible = Rect()
            val origin = Point()
            val inViewport = button?.getGlobalVisibleRect(visible, origin) == true &&
                visible.width() >= 16 && visible.height() >= 16
            observed += ", position=$position, bound=${holder?.bindingAdapterPosition}, " +
                "buttonShown=${button?.isShown}, enabled=${button?.isEnabled}, " +
                "clickable=${button?.isClickable}, size=${button?.width}x${button?.height}, visibleBounds=$visible"
            if (holder?.bindingAdapterPosition == position && button != null && button.isShown &&
                button.isEnabled && button.isClickable && inViewport && button.hasWindowFocus()) {
                val screen = IntArray(2).also(button::getLocationOnScreen)
                point = Point(screen[0] + visible.centerX() - origin.x,
                    screen[1] + visible.centerY() - origin.y)
                return@await true
            }
            if (positionedList !== list || positionedAdapter !== adapter || positionedAt != position) {
                // A backward scrollToPosition can put the bottom of a long card at the top
                // of a small viewport. Align the header actions instead and let layout finish.
                layout.scrollToPositionWithOffset(position, 0)
                positionedList = list
                positionedAdapter = adapter
                positionedAt = position
            }
            false
        }
        // Verify actual touch delivery, not merely a callable OnClickListener.
        val target = checkNotNull(point)
        val now = SystemClock.uptimeMillis()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, target.x.toFloat(), target.y.toFloat(), 0).also {
                try { instrumentation.sendPointerSync(it) } finally { it.recycle() }
            }
        }
    }

    private fun await(
        scenario: ActivityScenario<MainActivity>, step: String, details: (() -> String)? = null,
        check: (MainActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        while (true) {
            var ready = false
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
            scenario.onActivity { host ->
                try { ready = check(host) } catch (error: Throwable) { failure.set(error) }
            }
            failure.get()?.let { throw it }
            if (ready) return
            if (SystemClock.uptimeMillis() >= deadline) {
                val diagnostic = details?.invoke()?.let { " ($it)" }.orEmpty()
                throw AssertionError("Timed out waiting for $step$diagnostic")
            }
            SystemClock.sleep(25)
        }
    }
}
