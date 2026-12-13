package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Real policy execution plus parsed UI wiring, runnable without an Android runtime. */
class NativeConfigurationBehaviorTest {
    private val app = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .first { File(it, "src/main/res/menu/add_profile_menu.xml").isFile }
    private val source get() = File(app, "src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
    @Test fun latencyScopesClassifyOnlyDocumentedStatuses() {
        val statuses = listOf(-1, 0, 1, 2, 3, 4, 99)
        assertEquals(statuses, statuses.filter { LatencyTestStatus.matches(it, LatencyTestScope.ALL) })
        assertEquals(listOf(2, 3), statuses.filter { LatencyTestStatus.matches(it, LatencyTestScope.FAILED) })
        assertEquals(listOf(0), statuses.filter { LatencyTestStatus.matches(it, LatencyTestScope.UNTESTED) })
        val frozen = LatencyTestRequest(7, LatencyTestMethod.TCP, LatencyTestScope.FAILED)
        var visibleGroup = 7L
        visibleGroup = 9L
        assertEquals(7L, frozen.groupId)
        assertNotEquals(visibleGroup, frozen.groupId)
    }
    @Test fun productionSelectionFreezesTargetsBeforeResetAndExcludesActiveUnsupportedOtherGroups() {
        data class Target(val id: Long, val group: Long, var status: Int, val supported: Boolean = true)
        val rows = listOf(Target(1, 7, 2), Target(2, 7, 3), Target(3, 7, 0),
            Target(4, 8, 2), Target(5, 7, 2, false), Target(6, 7, 2), Target(1, 7, 2))
        val request = LatencyTestRequest(7, LatencyTestMethod.TCP, LatencyTestScope.FAILED)
        val selected = LatencyTestStatus.select(rows, request, setOf(6L),
            { it.id }, { it.group }, { it.status }, { it.supported })
        assertEquals(listOf(1L, 2L), selected.map { it.id })
        selected.forEach { it.status = 0 }
        assertEquals(listOf(1L, 2L), selected.map { it.id })
        assertEquals(2, selected.size)
    }
    @Test fun circleUsesTheVisiblePageToDecideTheNextGroup() {
        assertEquals(2, ConfigurationNavigation.groupDestination(1, 2))
        assertEquals(0, ConfigurationNavigation.groupDestination(2, 2))
        assertEquals(2, ConfigurationNavigation.groupDestination(0, 2))
        assertEquals(0, ConfigurationNavigation.groupDestination(2, -1))
        assertEquals(0, ConfigurationNavigation.groupDestination(0, 0))
    }
    @Test fun titleLocatesOffscreenSelectionOrReturnsToTopAndLongPressGoesToBottom() {
        val ids = listOf(3L, 5L, 9L)
        assertEquals(5L, ConfigurationNavigation.cardDestination(ids, 5L, selectedVisible = false, bottom = false))
        assertEquals(3L, ConfigurationNavigation.cardDestination(ids, 5L, selectedVisible = true, bottom = false))
        assertEquals(3L, ConfigurationNavigation.cardDestination(ids, 7L, selectedVisible = false, bottom = false))
        assertEquals(9L, ConfigurationNavigation.cardDestination(ids, 5L, selectedVisible = true, bottom = true))
        assertNull(ConfigurationNavigation.cardDestination(emptyList(), 5L, selectedVisible = false, bottom = false))
    }
    private data class Node(val id: Int, val group: Long, val name: String)
    @Test fun globalAndGroupSearchAreIndependentOfLatencyScope() {
        val nodes = listOf(Node(1, 1, "alpha"), Node(2, 2, "alpha"), Node(3, 1, "beta"))
        fun run(q: ProfileSearchQuery) = q.select(nodes, { it.group }, { n, t -> n.name.contains(t) }, { false }).map { it.id }
        assertEquals(listOf(1), run(ProfileSearchQuery("ALPHA", 1, false)))
        assertEquals(listOf(1, 2), run(ProfileSearchQuery("alpha", 1, true)))
        assertEquals(listOf(1, 3), run(ProfileSearchQuery("", 1, true)))
        val generation = ProfileSearchGeneration()
        val old = generation.begin(ProfileSearchQuery("alpha", 1, false))
        val fresh = generation.begin(ProfileSearchQuery("alpha", 1, true))
        assertFalse(generation.accepts(old)); assertTrue(generation.accepts(fresh))
        generation.invalidate(); assertFalse(generation.accepts(fresh))
    }
    @Test fun menusHaveRealParentChildStructureAndNoRetestShortcut() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(app, "src/main/res/menu/add_profile_menu.xml"))
        fun id(e: Element) = e.getAttribute("android:id").substringAfter('/')
        val all = doc.getElementsByTagName("item")
        val items = (0 until all.length).map { all.item(it) as Element }.associateBy { id(it) }
        fun children(key: String): List<String> {
            val menu = items.getValue(key).getElementsByTagName("menu").item(0)
            return (0 until menu.childNodes.length).mapNotNull { menu.childNodes.item(it) as? Element }
                .filter { it.tagName == "item" }.map(::id)
        }
        assertEquals(listOf("action_scan_qr_code", "action_import_clipboard", "action_import_file",
            "action_batch_operations", "action_new_group", "action_manual_input"), children("action_add"))
        assertEquals(listOf("action_batch_import_links", "action_batch_import_files"), children("action_batch_operations"))
        assertEquals(listOf("action_tcp_ping_all", "action_tcp_ping_failed", "action_tcp_ping_untested"), children("action_connection_tcp_ping"))
        assertEquals(listOf("action_url_test_all", "action_url_test_failed", "action_url_test_untested"), children("action_connection_url_test"))
        assertEquals(listOf(
            "action_update_subscription", "action_clear_configuration_info", "action_delete_configurations",
            "action_connection_tcp_ping", "action_connection_url_test", "action_order", "action_node_custom",
            "action_group_private_dns",
            "action_ip_query",
        ), children("action_misc"))
        assertEquals(listOf("action_clear_traffic_statistics", "action_connection_test_clear_results"), children("action_clear_configuration_info"))
        assertEquals(listOf("action_remove_duplicate", "action_connection_test_delete_unavailable"), children("action_delete_configurations"))
        assertEquals(listOf("action_order_custom", "action_node_filter"), children("action_node_custom"))
        val orderGroups = items.getValue("action_order").getElementsByTagName("group")
        assertEquals(listOf("group_order_items", "group_layout_items", "group_node_visibility"),
            (0 until orderGroups.length).map { id(orderGroups.item(it) as Element) })
        val expectedGroups = listOf(
            listOf("action_order_origin", "action_order_by_name", "action_order_by_delay"),
            listOf("action_layout_single", "action_layout_double"),
            listOf("action_hide_failed_nodes", "action_always_show_address"),
        )
        expectedGroups.forEachIndexed { index, expected ->
            val group = orderGroups.item(index) as Element
            val rows = group.getElementsByTagName("item")
            assertEquals(expected, (0 until rows.length).map { id(rows.item(it) as Element) })
            if (index < 2) assertEquals("single", group.getAttribute("android:checkableBehavior"))
        }
        val original = items.getValue("action_order_origin")
        assertEquals("@string/group_order_origin", original.getAttribute("android:title"))
        assertEquals("true", original.getAttribute("android:checked"))
        assertEquals("single", (original.parentNode as Element).getAttribute("android:checkableBehavior"))
        assertEquals("true", items.getValue("action_node_filter").getAttribute("android:checkable"))
        assertEquals("true", items.getValue("action_always_show_address").getAttribute("android:checkable"))
        assertFalse(items.containsKey("action_route_mode"))
        assertFalse(items.containsKey("action_edit_subscription_config"))
        assertFalse(items.containsKey("action_toggle_privacy_mask"))
        assertFalse(items.containsKey("action_search_nodes"))
        for (key in listOf("action_probe_group_ip_info", "action_hide_topology_information",
            "action_speed_topology", "action_speed_test_group", "action_speed_test_retry_failed",
            "action_order_by_download_speed", "action_order_by_upload_speed")) {
            assertFalse("Removed action $key", items.containsKey(key))
        }
        assertTrue(children("action_manual_input").contains("action_add_xhttp"))
    }
    @Test fun configurationMenuPersistsOriginalOrderAndRejectsAnInvalidFilter() {
        val retained = source.substringAfter("keepOpen = setOf(").substringBefore("))")
        assertTrue(retained.contains("R.id.action_order_origin"))
        assertTrue(retained.contains("R.id.action_node_filter"))
        val original = source.substringAfter("origin?.setOnMenuItemClickListener").substringBefore("byName?.setOnMenuItemClickListener")
        assertTrue(original.contains("setGroupOrder(menu, GroupOrder.ORIGIN)"))
        val persist = source.substringAfter("internal fun setGroupOrder(").substringBefore("fun checkOrderMenu(")
        assertTrue(persist.contains("GroupManager.updateGroup(group)"))
        assertFalse(source.contains("action_order_origin)?.isVisible"))
        val toggle = source.substringAfter("R.id.action_node_filter ->").substringBefore("R.id.action_hide_failed_nodes ->")
        assertTrue(toggle.contains("templateGroups.toggleFilter(groupId)"))
        assertTrue(toggle.contains(".setMessage(R.string.node_custom_filter_required)"))
        assertTrue(source.contains("filters.enabled(row.groupId)"))
        assertTrue(source.contains("templateGroups.filters().enabled(request.groupId)"))
        assertTrue(toggle.contains("item.isChecked = enabled"))
        assertFalse(toggle.contains("BuiltInTemplatesFragment"))
        assertTrue(source.contains("findItem(R.id.action_node_filter)?.isChecked = templateGroups.filters().enabled(group.id)"))
        assertEquals(2, Regex("NodeFilterPolicy\\.activeKeywords\\(").findAll(source).count())
        val resources = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(app, "src/main/res/values-zh-rCN/strings.xml")).getElementsByTagName("string")
        val warning = (0 until resources.length).map { resources.item(it) as Element }
            .single { it.getAttribute("name") == "node_custom_filter_required" }
        assertEquals("请在内置模板选项中，给自定义过滤添加过滤词！", warning.textContent)
    }
    @Test fun bothMethodsUseOneFrozenRequestAndGuardedBatch() {
        val reserved = source.substringAfter("private fun startReservedLatencyTest(").substringBefore("private fun emptyLatencyMessage(")
        assertTrue(reserved.contains("val request = pendingLatencyRequest ?: return"))
        assertTrue(reserved.indexOf("if (!DataStore.isTestTokenActive(token)) return") in 0 until reserved.indexOf("startLatencyBatch(request, token, review)"))
        val batch = source.substringAfter("private fun startLatencyBatch(").substringBefore("private companion object")
        val lifecycle = batch.indexOf("owner.lifecycleScope.launch(Dispatchers.Main")
        val io = batch.indexOf("val (ids, targets) = withContext(Dispatchers.IO)")
        val pages = batch.indexOf("LatencyTargetSnapshot.collect(dao.getIdsByGroup(request.groupId), dao::getEntities)")
        val select = batch.indexOf("LatencyTestSelector.select(page, request)")
        val guard = batch.indexOf("if (!test.canPublish()) return@launch", select)
        val projected = batch.indexOf("dao.getLatencyTargets(request.groupId)")
        assertTrue(projected in (io + 1) until pages)
        val live = batch.indexOf("test.startCards(targets)")
        val workers = batch.indexOf("LatencyBatch.run(ids, concurrency, { test.scopeIsCurrent() && DataStore.isTestTokenActive(token) })")
        assertTrue(lifecycle >= 0 && io > lifecycle && pages > io && select > pages &&
            guard > select && live > guard && workers > live)
        assertTrue(batch.indexOf("if (!test.canPublish()) return@launch", live) in (live + 1) until workers)
        assertTrue(batch.substring(workers).contains("getById(id)?.takeIf { it.groupId == request.groupId }"))
        assertTrue(batch.contains("request.method == LatencyTestMethod.TCP"))
        assertTrue(batch.contains("val concurrency = withContext(Dispatchers.IO) { DataStore.connectionTestConcurrent }"))
        assertFalse(batch.contains("urlWorkers"))
        assertFalse(batch.contains("GlobalScope"))
        assertFalse(batch.contains("getByGroup(request.groupId)"))
        assertTrue(batch.substringAfter("} finally {").contains("finishLatencyTest(test, request.groupId, completed, recording)"))
        val persistence = source.substringAfter("private suspend fun persistLatencyResults(").substringBefore("private class SupersededLatencyResults")
        assertTrue(persistence.contains("withLatencyWriter"))
        assertTrue(persistence.contains("write(measured.id, groupId"))
        assertFalse(persistence.contains("ProfileManager.updateProfile("))
        val end = source.substringAfter("fun end(showSummary: Boolean, interrupted: Boolean)")
            .substringBefore("fun counts()")
        assertTrue(end.indexOf("state = LatencyUiState.ENDED") in 0 until end.indexOf("latencyOverlay?.completed"))
        val cleanup = source.substringAfter("private suspend fun finishLatencyTest(").substringBefore("private fun startLatencyBatch(")
        val persisted = cleanup.indexOf("persistLatencyResults(test, test.token, groupId)")
        val released = cleanup.indexOf("DataStore.releaseTestToken(test.token)")
        assertTrue(cleanup.contains("withContext(NonCancellable)") && persisted >= 0 && released > persisted)
        assertFalse(source.contains("refreshSurgeStatusHeader"))
    }
    @Test fun initialGroupLoadRunsOnlyAfterPagerAndTabCallbacksAreInstalled() {
        val setup = source.substringAfter("adapter = GroupPagerAdapter()").substringBefore("private fun bindGroupTab(")
        val transition = setup.indexOf("resetPageTransition()")
        val load = setup.indexOf("adapter.reload()")
        assertTrue(transition >= 0 && load > transition)
        assertTrue(setup.substringBefore("adapter.reload()").contains("groupPager.adapter = adapter"))
        val adapterBody = source.substringAfter("inner class GroupPagerAdapter").substringBefore("class GroupFragment")
        assertFalse(Regex("init\\s*\\{\\s*reload\\(").containsMatchIn(adapterBody))
    }

    @Test fun tabActionsUseStableIdAndPre26Timing() {
        val quick = File(app, "src/main/java/io/nekohasekai/sagernet/widget/QuickLongPress.kt").readText()
        assertTrue(quick.contains("TIMEOUT_MILLIS = 200L"))
        val binding = source.substringAfter("private fun bindGroupTab(").substringBefore("private fun syncGroupTabs(")
        assertTrue(binding.contains("val id = group.id"))
        assertTrue(binding.contains("firstOrNull { it.id == id }"))
        assertTrue(binding.indexOf("TooltipCompat.setTooltipText(tab.view, null)") in 0 until binding.indexOf("QuickLongPress(tab.view)"))
        assertTrue(binding.contains("id in duplicateGroupIds"))
        val section = source.substringAfter("private fun showTabGroupMenu").substringBefore("private var pendingLatencyRequest")
        val dispatch = section.substringAfter("onItem = action@").substringBefore("onDismissed =")
        assertTrue(dispatch.indexOf("if (!valid()) return@action false") in 0 until dispatch.indexOf("when (item.itemId)"))
        for ((id, method) in listOf("clipboard" to "toClipboard", "file" to "toFile")) {
            assertTrue(dispatch.contains("R.id.action_quick_export_$id -> export { groupActions.$method(group.displayName(), it) }"))
        }
        val yaml = dispatch.substringAfter("R.id.action_quick_export_yaml -> {").substringBefore("R.id.action_quick_clear_group")
        assertTrue(section.contains("SubscriptionConfigStore.read(group.id)?.takeIf"))
        assertTrue(section.contains("it.originalYaml != null"))
        assertTrue(section.contains("findItem(R.id.action_quick_export_yaml).isVisible = yamlRevision != null"))
        assertTrue(yaml.contains("val revision = yamlRevision ?: return@action false"))
        assertTrue(yaml.contains("groupActions.toOriginalYaml(group.displayName(), group.id, revision)"))
        assertFalse(yaml.contains("export {"))
        assertTrue(dispatch.contains("R.id.action_quick_replace_credentials -> showGroupCredentialSheet("))
        assertTrue(section.contains("GroupCredentialStore.available(group.id) && tabGroupPopup === popup && valid()"))
        assertTrue(section.contains("GroupExportSelection(group.id, matches, hiddenIds, hideFailed, blocked)"))
    }

    @Test fun tabGroupExportsAreOneSectionBetweenEditingAndCleanup() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(app, "src/main/res/menu/configuration_group_quick_menu.xml")).documentElement
        fun children(e: Element) = (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }
        fun id(e: Element) = e.getAttribute("android:id").substringAfter('/')
        val sections = children(root)
        assertEquals(listOf("action_quick_edit_group", "action_quick_edit_config", "action_quick_jump_group",
            "group_quick_export", "group_quick_cleanup"), sections.map(::id))
        val actions = children(sections[3])
        assertEquals(listOf("action_quick_export_config", "action_quick_replace_credentials"), actions.map(::id))
        assertTrue(children(actions[1]).isEmpty())
        assertEquals("false", actions[1].getAttribute("android:enabled"))
        val export = actions.first()
        assertEquals("action_quick_export_config", id(export))
        val submenu = children(export).single()
        assertEquals("menu", submenu.tagName)
        assertEquals(listOf("action_quick_export_clipboard", "action_quick_export_file", "action_quick_export_yaml"),
            children(submenu).map(::id))
        assertEquals(listOf("action_quick_clear_group", "action_quick_delete_group"), children(sections[4]).map(::id))
    }
}
