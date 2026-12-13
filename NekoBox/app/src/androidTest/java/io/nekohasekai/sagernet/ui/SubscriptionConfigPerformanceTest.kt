package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.group.RawUpdater
import org.yaml.snakeyaml.Yaml
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import io.github.rosemoe.sora.R as SoraR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
class SubscriptionConfigPerformanceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun yaml() = benchmark(Format.YAML)
    @Test fun base64() = benchmark(Format.BASE64)
    @Test fun jsonProfile() = benchmark(Format.JSON)
    @Test fun plain() = benchmark(Format.PLAIN)

    @Test fun uncachedSubscriptionWithUrlUsesOnlyStoredNodesAndBackCloses() {
        val group = ProxyGroup(name = "Offline editor", type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean().apply {
            link = "http://192.0.2.1:8080/subscription"
        })
        val id = SagerDatabase.groupDao.createGroup(group)
        try {
            fun assertLocalEditor(label: String, expected: String, editable: Boolean, systemBack: Boolean = false) {
                ActivityScenario.launch<SubscriptionConfigActivity>(SubscriptionConfigActivity.intent(app, id)).use { scenario ->
                    lateinit var editor: CodeEditor
                    lateinit var toolbar: Toolbar
                    lateinit var dnsButton: View
                    frame(scenario, "$label: local document ready (editable=$editable)", {
                        dnsButton.isShown == editable && editor.isEditable == editable &&
                            toolbar.findViewById<View>(R.id.action_apply) != null &&
                            (expected.isEmpty() || editor.text.toString().contains(expected))
                    }) { activity ->
                        editor = activity.findViewById(R.id.editor)
                        toolbar = activity.findViewById(R.id.toolbar)
                        dnsButton = activity.findViewById(R.id.btn_extract_dns)
                    }
                    val finished = CountDownLatch(1)
                    val back = if (systemBack) "system Back dispatcher" else "toolbar close button"
                    scenario.onActivity { activity ->
                        val text = editor.text.toString()
                        if (expected.isEmpty()) assertEquals("$label: no stored nodes", "", text)
                        else assertTrue("$label: missing stored node $expected (length=${text.length})", text.contains(expected))
                        assertFalse("$label: loaded legacy DNS fragment", text.contains("dns-query"))
                        assertFalse("$label: loaded imported hosts as editor content", text.contains("192.0.2.53"))
                        val retryTitle = app.getString(R.string.subscription_config_fetch_remote)
                        assertFalse("$label: offered a remote fetch", (0 until toolbar.menu.size()).any {
                            toolbar.menu.getItem(it).title == retryTitle
                        })
                        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_DESTROY && activity.isFinishing) finished.countDown()
                        })
                        if (systemBack) {
                            activity.onBackPressedDispatcher.onBackPressed()
                        } else {
                            val close = requireNotNull(toolbar.descendants().filterIsInstance<ImageButton>()
                                .singleOrNull { it.drawable === toolbar.navigationIcon }) { "$label: missing $back" }
                            assertTrue("$label: could not click $back", close.isShown && close.isEnabled && close.performClick())
                        }
                    }
                    val closed = finished.await(8, TimeUnit.SECONDS)
                    assertTrue("$label: $back did not finish the activity (state=${scenario.state})", closed)
                }
            }
            SubscriptionConfigStore.saveImportedHosts(id, "hosts: {node.example: 192.0.2.53}")
            assertLocalEditor("uncached, no nodes", "", editable = true)
            SagerDatabase.proxyDao.addProxy(ProxyEntity(groupId = id).apply {
                putBean(SOCKSBean().apply {
                    name = "Stored Node"
                    serverAddress = "node.example"
                    serverPort = 1080
                    initializeDefaultValues()
                })
            })
            assertLocalEditor("uncached, stored node", "socks5://node.example:1080", editable = true, systemBack = true)
            val fragment = "dns: {nameserver: [https://example.test/dns-query]}\nhosts: {node.example: '192.0.2.52'}"
            SubscriptionConfigStore.save(id, fragment, "legacy")
            assertLocalEditor("legacy DNS fragment, stored node", "socks5://node.example:1080", editable = false)
            // sUoT has no portable URI. Opening a read-only legacy group must still expose
            // both nodes in an exact YAML draft, including the original DNS/Hosts fragment.
            SagerDatabase.proxyDao.addProxy(ProxyEntity(groupId = id).putBean(SOCKSBean().apply {
                name = "Local Envelope"
                serverAddress = "local-envelope.example"
                serverPort = 1080
                sUoT = true
                initializeDefaultValues()
            }))
            ActivityScenario.launch<SubscriptionConfigActivity>(SubscriptionConfigActivity.intent(app, id)).use { scenario ->
                lateinit var editor: CodeEditor
                frame(scenario, "read-only recovered YAML", {
                    !editor.isEditable && "proxies:" in editor.text.toString()
                }) { activity -> editor = activity.findViewById(R.id.editor) }
                var text = ""
                scenario.onActivity {
                    text = editor.text.toString()
                    assertFalse(editor.historyActionEnabled(R.id.action_apply))
                }
                val nodes = runBlocking { RawUpdater.validateEditableConfig(text) }
                assertEquals(2, nodes.size)
                assertTrue(nodes.filterIsInstance<SOCKSBean>().single { it.name == "Local Envelope" }.sUoT == true)
                val parsed = Yaml().load<Map<String, Any?>>(text)
                Yaml().load<Map<String, Any?>>(fragment).forEach { (k, v) -> assertEquals(v, parsed[k]) }
            }
            assertEquals(fragment, SubscriptionConfigStore.read(id)?.content)
            assertEquals(2L, SagerDatabase.proxyDao.countByGroup(id))
        } finally {
            SubscriptionConfigStore.delete(id)
            SagerDatabase.proxyDao.deleteByGroup(id)
            SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup)
        }
    }

    @Test
    fun selectingCachedTextKeepsSaveDisabledAndEditingEnablesRealSave() {
        val original = "socks5://node.example:1080#node\n"
        val updated = original.replace("#node", "#node-edited")
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "Editor save", type = GroupType.BASIC))
        try {
            SubscriptionConfigStore.save(id, original, "editor-test")
            ActivityScenario.launch<SubscriptionConfigActivity>(SubscriptionConfigActivity.intent(app, id)).use { scenario ->
                lateinit var editor: CodeEditor
                lateinit var toolbar: Toolbar
                fun save() = toolbar.findViewById<View>(R.id.action_apply)
                frame(scenario, "cached editor and toolbar ready", {
                    editor.isEditable && editor.text.toString() == original && save() != null
                }) { activity ->
                    editor = activity.findViewById(R.id.editor)
                    toolbar = activity.findViewById(R.id.toolbar)
                }
                frame(scenario, "select cached text", { editor.selection() == (0 to original.length) }) { activity ->
                    assertFalse(requireNotNull(save()).isEnabled)
                    val panel = editor.getComponent(EditorTextActionWindow::class.java).view
                    val background = panel.background as GradientDrawable
                    assertEquals(activity.getColor(R.color.pre26_card_surface), background.color?.defaultColor)
                    assertTrue(background.cornerRadius >= 24f * editor.dpUnit)
                    val selectAll = panel.findViewById<ImageButton>(SoraR.id.panel_btn_select_all)
                    assertEquals(activity.getColor(R.color.surge_text_primary), selectAll.imageTintList?.defaultColor)
                    editor.requestFocus()
                    assertTrue(selectAll.performClick())
                }
                frame(scenario, "editor save enabled after changing the document", { save()?.isEnabled == true }) {
                    assertFalse(requireNotNull(save()).isEnabled)
                    editor.setSelection(0, original.length - 1)
                    assertTrue(requireNotNull(editor.onCreateInputConnection(EditorInfo())).commitText("-edited", 1))
                    assertEquals(updated, editor.text.toString())
                }
                val finished = CountDownLatch(1)
                scenario.onActivity { activity ->
                    activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_DESTROY && activity.isFinishing) finished.countDown()
                    })
                    val button = requireNotNull(save())
                    assertTrue(button.isEnabled && button.performClick())
                }
                assertTrue("Successful save closes the editor", finished.await(8, TimeUnit.SECONDS))
                assertEquals(updated, SubscriptionConfigStore.read(id)?.content)
            }
        } finally {
            try {
                SubscriptionConfigStore.delete(id)
            } finally {
                SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup)
            }
        }
    }

    @Test
    fun overflowOnlyOffersSearchAndWrapForImportedLinksAndYaml() {
        val documents = listOf("socks5://node.example:1080#sample\n",
            "proxies:\n  - {name: sample, type: socks5, server: node.example, port: 1080}\n")
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "Editor without conversion", type = GroupType.BASIC))
        try {
            for (document in documents) {
                SubscriptionConfigStore.save(id, document, "editor-test")
                ActivityScenario.launch<SubscriptionConfigActivity>(SubscriptionConfigActivity.intent(app, id)).use { scenario ->
                    lateinit var editor: CodeEditor
                    frame(scenario, "original document is ready", {
                        editor.isEditable && editor.text.toString() == document
                    }) { editor = it.findViewById(R.id.editor) }
                    scenario.onActivity { activity ->
                        val menu = activity.buildEditorOverflow(activity.findViewById<Toolbar>(R.id.toolbar))
                        val visible = (0 until menu.size()).map(menu::getItem).filter { it.isVisible }
                        assertEquals(setOf(R.id.action_config_search, R.id.action_config_wrap), visible.map { it.itemId }.toSet())
                        assertEquals(2, visible.size)
                        assertTrue(visible.all { it.isEnabled })
                        val detect = activity.findViewById<View>(R.id.btn_extract_dns)
                        assertTrue(detect.isShown && detect.isEnabled)
                        assertEquals(document, editor.text.toString())
                    }
                }
                assertEquals(document, SubscriptionConfigStore.read(id)?.content)
            }
        } finally {
            SubscriptionConfigStore.delete(id)
            SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup)
        }
    }

    @Test
    fun rebuildingEitherLayoutBlocksInputUntilTheLatestDocumentIsReady() {
        val original = "label: original\n# second line"
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "Editor layout", type = GroupType.SUBSCRIPTION))
        try {
            SubscriptionConfigStore.save(id, original, "editor-test")
            val intent = SubscriptionConfigActivity.intent(app, id)
            ActivityScenario.launch<SubscriptionConfigActivity>(intent).use { scenario ->
                lateinit var editor: CodeEditor
                frame(scenario, "initial layout", { editor.isEditable && editor.text.toString() == original }) {
                    editor = it.findViewById(R.id.editor)
                }
                for (wrap in listOf(false, true)) {
                    val latest = "latest\n${"abcdefghij".repeat(40)}\nlast"
                    frame(scenario, "latest layout (wrap=$wrap)", { editor.isEditable && editor.text.toString() == latest }) {
                        val previousConnection = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
                        editor.setSelection(0, 0)
                        assertTrue(previousConnection.commitText("x", 1))
                        val beforeRebuild = editor.text.toString()
                        assertTrue(editor.canUndo())
                        editor.setTextSizePx(editor.textSizePx + 1f)
                        editor.setSelectionRegion(0, 0, 0, 2, false)
                        previousConnection.performContextMenuAction(android.R.id.cut)
                        previousConnection.performContextMenuAction(android.R.id.undo)
                        assertEquals(beforeRebuild, editor.text.toString())
                        editor.setWordwrap(wrap)
                        editor.setText("superseded\n${"obsolete\n".repeat(100)}")
                        assertFalse("Input must close in the same turn as the rebuild", editor.isEditable)
                        assertFalse(previousConnection.commitText("!", 1))
                        editor.setText(latest)
                        assertFalse(editor.isEditable)
                    }
                    scenario.onActivity {
                        assertEquals(wrap, editor.isWordwrap)
                        val lastLine = editor.text.lineCount - 1
                        assertEquals(lastLine, editor.layout.getLineNumberForRow(editor.layout.rowCount - 1))
                        if (wrap) assertTrue(editor.layout.rowCount > editor.text.lineCount)
                        editor.setSelection(lastLine, 4)
                        assertTrue(requireNotNull(editor.onCreateInputConnection(EditorInfo())).commitText("!", 1))
                        assertEquals("$latest!", editor.text.toString())
                        editor.undo()
                        assertEquals(latest, editor.text.toString())
                    }
                }
            }
        } finally {
            try {
                SubscriptionConfigStore.delete(id)
            } finally {
                SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup)
            }
        }
    }

    @Test
    fun searchOptionsUseLatestDocumentAndReplaceAllRemainsUndoable() {
        val header = "label: sample\r\n"
        val original = header + "CAT cat cat_\r\ndog cat"
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "Editor search", type = GroupType.SUBSCRIPTION))
        try {
            SubscriptionConfigStore.save(id, original, "editor-test")
            val intent = SubscriptionConfigActivity.intent(app, id)
            ActivityScenario.launch<SubscriptionConfigActivity>(intent).use { scenario ->
                lateinit var editor: CodeEditor
                lateinit var panel: ViewGroup
                lateinit var query: EditText
                lateinit var replacement: EditText
                lateinit var count: TextView
                frame(scenario, "ready for search", { editor.isEditable && editor.text.toString() == original }) { activity ->
                    editor = activity.findViewById(R.id.editor)
                    panel = activity.findViewById(R.id.search_panel)
                    query = panel.findViewById(R.id.config_find_input)
                    replacement = panel.findViewById(R.id.config_replacement_input)
                    count = panel.findViewById(R.id.search_match_count)
                }
                fun total(value: Int) = count.text.toString() == app.getString(R.string.config_editor_match_total, value)
                fun position(current: Int, value: Int) =
                    count.text.toString() == app.getString(R.string.config_editor_match_position, current, value)

                frame(scenario, "default case-insensitive count", { total(4) }) { activity ->
                    val find = activity.buildEditorOverflow(activity.findViewById<Toolbar>(R.id.toolbar))
                        .findItem(R.id.action_config_search)
                    assertTrue(activity.onOptionsItemSelected(find))
                    query.setText("cat")
                    editor.requestFocus()
                    activity.getSystemService(InputMethodManager::class.java)
                        .hideSoftInputFromWindow(editor.windowToken, 0)
                }
                frame(scenario, "whole words with case sensitivity", { total(2) }) {
                    // The three rows stay in visual and focus order when the panel opens.
                    assertEquals(listOf(count, query, replacement), List(panel.childCount) { index ->
                        (panel.getChildAt(index) as ViewGroup).getChildAt(0)
                    })
                    click(panel, R.string.config_editor_match_case)
                    click(panel, R.string.config_editor_whole_word)
                }
                frame(scenario, "previous wraps", { position(2, 2) && editor.selection() == (header.length + 18 to header.length + 21) }) {
                    click(panel, R.string.subscription_config_previous_match)
                }
                frame(scenario, "next wraps", { position(1, 2) && editor.selection() == (header.length + 4 to header.length + 7) }) {
                    click(panel, R.string.subscription_config_next_match)
                }
                frame(scenario, "regex syntax error", { query.error != null }) {
                    click(panel, R.string.config_editor_regex)
                    query.setText("[")
                }
                frame(scenario, "single regex replacement", { editor.isEditable && editor.text.toString() == header + "CAT [cat] cat_\r\ndog cat" }) {
                    query.setText("(cat)")
                    replacement.setText("[\$1]")
                    click(panel, R.string.subscription_config_replace)
                }
                val updated = header + "CAT [cat] cat_\r\ndog cat! cat"
                val replaced = header + "CAT [new] cat_\r\ndog new! new"
                frame(scenario, "replacement on the old document is dropped", { total(3) && editor.text.toString() == updated }) {
                    assertTrue(editor.isEditable)
                    replacement.setText("obsolete")
                    click(panel, R.string.subscription_config_replace_all)
                    val text = editor.text
                    val lastLine = text.lineCount - 1
                    text.insert(lastLine, text.getColumnCount(lastLine), "! cat")
                    editor.setSelection(lastLine, text.getColumnCount(lastLine), false)
                }
                frame(scenario, "replace all on current document", {
                    editor.isEditable && editor.text.toString() == replaced && editor.historyActionEnabled(R.id.action_editor_undo)
                }) {
                    query.setText("cat")
                    replacement.setText("new")
                    click(panel, R.string.subscription_config_replace_all)
                }
                frame(scenario, "undo replace all", {
                    editor.isEditable && editor.text.toString() == updated && editor.historyActionEnabled(R.id.action_editor_redo)
                }) { activity ->
                    val undo = requireNotNull(activity.findViewById<View>(R.id.action_editor_undo))
                    assertTrue(undo.isEnabled && undo.performClick())
                }
                frame(scenario, "redo replace all", { editor.isEditable && editor.text.toString() == replaced }) { activity ->
                    val redo = requireNotNull(activity.findViewById<View>(R.id.action_editor_redo))
                    assertTrue(redo.isEnabled && redo.performClick())
                }
            }
        } finally {
            try {
                SubscriptionConfigStore.delete(id)
            } finally {
                SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup)
            }
        }
    }

    @Test
    fun replacementsRevealTheirNewPositionsAcrossDistantRows() {
        val gap = "# padding\n".repeat(150)
        val first = "target-short\nend"
        val last = "target-much-longer\nend"
        val original = "label: |\n$gap$first\n$gap$last\n$gap"
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "Replacement viewport", type = GroupType.SUBSCRIPTION))
        try {
            SubscriptionConfigStore.save(id, original, "editor-test")
            ActivityScenario.launch<SubscriptionConfigActivity>(SubscriptionConfigActivity.intent(app, id)).use { scenario ->
                lateinit var editor: CodeEditor
                lateinit var panel: ViewGroup
                lateinit var query: EditText
                lateinit var replacement: EditText
                frame(scenario, "ready for replacement", { editor.isEditable && editor.text.toString() == original }) { activity ->
                    editor = activity.findViewById(R.id.editor)
                    panel = activity.findViewById(R.id.search_panel)
                    query = panel.findViewById(R.id.config_find_input)
                    replacement = panel.findViewById(R.id.config_replacement_input)
                    editor.setWordwrap(true)
                }
                fun revealed(start: Int, end: Int): Boolean {
                    if (!editor.isEditable || editor.selection() != (start to end)) return false
                    return listOf(start, end).all { offset ->
                        val position = editor.text.indexer.getCharPosition(offset)
                        val x = editor.getCharOffsetX(position.line, position.column)
                        val y = editor.getCharOffsetY(position.line, position.column)
                        x >= 0f && x < editor.width && y >= editor.rowHeight && y <= editor.height
                    }
                }
                val firstNew = "new-$first!"
                val afterSingle = original.replaceFirst(first, firstNew)
                val singleStart = afterSingle.indexOf(firstNew)
                frame(scenario, "single replace reveals its own multiline insertion", {
                    editor.text.toString() == afterSingle && revealed(singleStart, singleStart + firstNew.length)
                }) { activity ->
                    val find = activity.buildEditorOverflow(activity.findViewById<Toolbar>(R.id.toolbar))
                        .findItem(R.id.action_config_search)
                    assertTrue(activity.onOptionsItemSelected(find))
                    editor.requestFocus()
                    activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken, 0)
                    click(panel, R.string.config_editor_regex)
                    query.setText("(target-[a-z-]+\\nend)")
                    replacement.setText("new-\$1!")
                    click(panel, R.string.subscription_config_replace)
                }
                val finalNew = "[$last]"
                val afterAll = afterSingle.replace(first, "[$first]").replace(last, finalNew)
                val finalStart = afterAll.indexOf(finalNew)
                frame(scenario, "replace all reveals the expanded last capture", {
                    editor.text.toString() == afterAll && revealed(finalStart, finalStart + finalNew.length)
                }) {
                    replacement.setText("[\$1]")
                    click(panel, R.string.subscription_config_replace_all)
                }
                val removed = afterAll.replace("[$first]", "").replace(finalNew, "")
                val finalDeletion = finalStart - "[$first]".length
                frame(scenario, "replace all with empty text reveals the final deletion caret", {
                    editor.text.toString() == removed && revealed(finalDeletion, finalDeletion)
                }) {
                    query.setText("\\[target-[a-z-]+\\nend\\]")
                    replacement.setText("")
                    click(panel, R.string.subscription_config_replace_all)
                }
                frame(scenario, "undo restores the document before the empty replacement", {
                    editor.isEditable && editor.text.toString() == afterAll
                }) { activity ->
                    assertTrue(activity.findViewById<View>(R.id.action_editor_undo).performClick())
                }
            }
        } finally {
            try {
                SubscriptionConfigStore.delete(id)
            } finally {
                SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup)
            }
        }
    }

    private fun benchmark(format: Format) {
        for (lines in listOf(30_000, 70_000)) {
            val fixture = fixture(format, lines)
            withBenchmarkSource(format, fixture) { intent ->
                val label = "$format/$lines (${fixture.toByteArray().size} bytes)"
                record(label, listOf(exercise(intent, fixture)), warmup = true)
                val runs = List(3) { exercise(intent, fixture) }
                val results = record(label, runs)
                val large = lines == 70_000
                val limits = listOf(
                    Limit("open", results.getValue("open"), if (large) 1800 else 1250, 3100),
                    Limit("scroll", results.getValue("scroll"), 85, 300),
                    Limit("type", results.getValue("type"), 85, 300),
                    Limit("find_tail", results.getValue("find_tail"), if (large) 450 else 350, 900),
                    Limit("replace_all", results.getValue("replace_all"), if (large) 1050 else 700, 2200),
                    Limit("undo", results.getValue("undo"), if (large) 1000 else 650, 2100),
                )
                val failures = limits.mapNotNull { (name, summary, budget, ceiling) ->
                    val typical = if (name == "scroll" || name == "type") summary.p90 else summary.median
                    if (typical <= budget && summary.max <= ceiling) null
                    else "$name ${summary.describe()} limits typical=$budget max=$ceiling ms"
                }
                assertTrue("$label: ${failures.joinToString()}", failures.isEmpty())
            }
        }
    }

    private inline fun withBenchmarkSource(format: Format, fixture: String, test: (Intent) -> Unit) {
        if (format == Format.JSON) {
            val previousId = DataStore.editingId
            val previousConfig = DataStore.serverConfig
            try {
                DataStore.editingId = 0L // The same draft slot as a new JSON profile.
                DataStore.serverConfig = fixture
                assertEquals(fixture, DataStore.serverConfig)
                test(SubscriptionConfigActivity.jsonProfileIntent(app, 0L))
            } finally {
                DataStore.serverConfig = previousConfig
                DataStore.editingId = previousId
            }
            return
        }
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "Editor benchmark $format", type = GroupType.SUBSCRIPTION))
        try {
            val cached = if (format == Format.BASE64) Base64.getMimeEncoder()
                .encodeToString(fixture.encodeToByteArray()) else fixture
            SubscriptionConfigStore.save(id, cached, "editor-benchmark")
            test(SubscriptionConfigActivity.intent(app, id))
        } finally {
            try { SubscriptionConfigStore.delete(id) }
            finally { SagerDatabase.groupDao.getById(id)?.let(SagerDatabase.groupDao::deleteGroup) }
        }
    }

    private fun exercise(intent: Intent, fixture: String): Map<String, List<Double>> {
        val opening = CommittedFrame()
        val body = fixture.indexOf(LONG_MARKER)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity !is SubscriptionConfigActivity) return
                val groupKey = SubscriptionConfigActivity.EXTRA_GROUP_ID
                if (!activity.intent.filterEquals(intent) ||
                    activity.intent.getLongExtra(groupKey, 0L) != intent.getLongExtra(groupKey, 0L)) return
                app.unregisterActivityLifecycleCallbacks(this)
                val editor = activity.findViewById<CodeEditor>(R.id.editor)
                opening.watch(activity.window.decorView, diagnostics = {
                    "shown=${editor.isShown}, enabled=${editor.isEnabled}, size=${editor.width}x${editor.height}, " +
                        "windowFocus=${editor.hasWindowFocus()}, visibleLines=${editor.firstVisibleLine}..${editor.lastVisibleLine}, " +
                        "length=${editor.text.length}/${fixture.length}, marker=${containsAt(editor.text, body, LONG_MARKER)}, " +
                        "editable=${editor.isEditable}, rebuilding=${(editor as ConfigCodeEditor).isRebuildingLayout}"
                }) {
                    val text = editor.text
                    editor.isShown && editor.isEnabled && editor.width > 0 &&
                        editor.hasWindowFocus() && 1 in editor.firstVisibleLine..editor.lastVisibleLine &&
                        text.length == fixture.length &&
                        containsAt(text, body, LONG_MARKER) && editor.isEditable
                }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(callbacks)
        opening.start = System.nanoTime()
        try {
            return ActivityScenario.launch<SubscriptionConfigActivity>(intent).use { scenario ->
                val result = linkedMapOf("open" to listOf(opening.await("first usable frame")))
                lateinit var editor: CodeEditor
                lateinit var panel: ViewGroup
                lateinit var findInput: EditText
                lateinit var replacementInput: EditText
                scenario.onActivity { activity ->
                    editor = activity.findViewById(R.id.editor)
                }

                result["scroll"] = scroll(scenario, editor)
                scenario.onActivity { activity ->
                    val find = activity.buildEditorOverflow(activity.findViewById<Toolbar>(R.id.toolbar))
                        .findItem(R.id.action_config_search)
                    assertTrue(find.isEnabled && activity.onOptionsItemSelected(find))
                    panel = activity.findViewById(R.id.search_panel)
                    findInput = panel.findViewById(R.id.config_find_input)
                    replacementInput = panel.findViewById(R.id.config_replacement_input)
                    findInput.setText(TAIL_MARKER)
                    editor.requestFocus()
                    activity.getSystemService(InputMethodManager::class.java)
                        .hideSoftInputFromWindow(editor.windowToken, 0)
                }
                val tail = fixture.indexOf(TAIL_MARKER)
                result["find_tail"] = listOf(frame(scenario, "find tail", {
                    editor.selection() == (tail to tail + TAIL_MARKER.length) &&
                        editor.text.lineCount - 1 in editor.firstVisibleLine..editor.lastVisibleLine
                }) { click(panel, R.string.subscription_config_next_match) })

                // Edit inside the long line using the real editor input connection.
                frame(scenario, "find long line", {
                    editor.selection() == (body to body + LONG_MARKER.length) &&
                        1 in editor.firstVisibleLine..editor.lastVisibleLine
                }) {
                    findInput.setText(LONG_MARKER)
                    click(panel, R.string.subscription_config_next_match)
                }
                scenario.onActivity {
                    editor.setSelection(editor.cursor.leftLine, editor.cursor.leftColumn)
                    editor.requestFocus()
                }
                result["type"] = List(8) { index ->
                    frame(scenario, "type ${index + 1}", {
                        val text = editor.text
                        text.length == fixture.length + index + 1 && text[body + index] == 'x'
                    }) { assertTrue(requireNotNull(editor.onCreateInputConnection(EditorInfo())).commitText("x", 1)) }
                }
                val typed = fixture.substring(0, body) + "x".repeat(8) + fixture.substring(body)
                val replaced = typed.replace(REPLACE_MARKER, REPLACEMENT)
                val first = typed.indexOf(REPLACE_MARKER)
                val last = replaced.lastIndexOf(REPLACEMENT)
                scenario.onActivity {
                    assertEquals(typed, editor.text.toString())
                    findInput.setText(REPLACE_MARKER)
                    replacementInput.setText(REPLACEMENT)
                }
                result["replace_all"] = listOf(frame(scenario, "replace all", {
                    val text = editor.text
                    editor.isEditable && editor.historyActionEnabled(R.id.action_editor_undo) &&
                        text.length == replaced.length && containsAt(text, first, REPLACEMENT) &&
                        containsAt(text, last, REPLACEMENT)
                }) { click(panel, R.string.subscription_config_replace_all) })
                scenario.onActivity { assertEquals(replaced, editor.text.toString()) }
                result["undo"] = listOf(frame(scenario, "undo replace all", {
                    val text = editor.text
                    editor.isEditable && text.length == typed.length && containsAt(text, first, REPLACE_MARKER)
                }) { activity ->
                    val undo = requireNotNull(activity.findViewById<View>(R.id.action_editor_undo))
                    assertTrue(undo.isEnabled && undo.performClick())
                })
                scenario.onActivity { assertEquals(typed, editor.text.toString()) }
                result
            }
        } finally {
            app.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    private fun scroll(scenario: ActivityScenario<SubscriptionConfigActivity>, editor: CodeEditor): List<Double> {
        val count = 16
        var startOffset = 0
        var down = 0L
        fun touch(action: Int, step: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                editor.width * .5f, editor.height * (.90f - if (step == 0) 0f else .17f + .56f * (step - 1) / (count - 1)), 0)
            try {
                editor.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        scenario.onActivity {
            startOffset = editor.offsetY
            down = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, 0)
        }
        try {
            return List(count) { step ->
                var before = 0
                frame(scenario, "scroll ${step + 1}", {
                    editor.offsetY > before
                }) {
                    before = editor.offsetY
                    touch(MotionEvent.ACTION_MOVE, step + 1)
                }
            }
        } finally {
            scenario.onActivity {
                touch(MotionEvent.ACTION_CANCEL, count)
                assertTrue("Swipe must move the editor viewport", editor.offsetY > startOffset + 24)
            }
        }
    }

    private fun frame(
        scenario: ActivityScenario<SubscriptionConfigActivity>, name: String,
        ready: () -> Boolean = { true }, action: (SubscriptionConfigActivity) -> Unit,
    ): Double {
        val frame = CommittedFrame()
        scenario.onActivity { activity ->
            frame.watch(activity.window.decorView, ready = ready)
            frame.start = System.nanoTime()
            action(activity)
        }
        return frame.await(name)
    }

    private class CommittedFrame {
        var start = 0L
        private var end = 0L
        private val committed = CountDownLatch(1)
        @Volatile private var expired = false
        @Volatile private var lastState = "no pre-draw"

        fun watch(decor: View, diagnostics: (() -> String)? = null, ready: () -> Boolean) {
            val commit = Runnable {
                if (committed.count != 0L) {
                    end = System.nanoTime()
                    committed.countDown()
                }
            }
            decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val observer = decor.viewTreeObserver
                    if (expired || committed.count == 0L || System.nanoTime() - start >= TIMEOUT_NANOS) {
                        observer.removeOnPreDrawListener(this)
                        observer.unregisterFrameCommitCallback(commit)
                        return true
                    }
                    if (ready()) {
                        check(decor.isHardwareAccelerated) { "Frame timing requires a hardware-rendered window" }
                        lastState = "ready, awaiting hardware frame commit"
                        // The callback may be captured by a traversal that never submits a buffer.
                        // Re-arm it on the next eligible draw until we receive a real commit.
                        observer.unregisterFrameCommitCallback(commit)
                        observer.registerFrameCommitCallback(commit)
                    } else {
                        observer.unregisterFrameCommitCallback(commit)
                        lastState = diagnostics?.invoke() ?: "readiness predicate not satisfied"
                    }
                    // Invalidation inside onPreDraw can be consumed by this traversal. Schedule
                    // the next vsync while pending, including when the cursor does not blink.
                    decor.postOnAnimation {
                        if (!expired && committed.count != 0L) decor.invalidate()
                    }
                    return true
                }
            })
            decor.postInvalidateOnAnimation()
        }

        fun await(name: String): Double {
            val remaining = (TIMEOUT_NANOS - (System.nanoTime() - start)).coerceAtLeast(0L)
            val received = committed.await(remaining, TimeUnit.NANOSECONDS) && end - start <= TIMEOUT_NANOS
            expired = !received
            assertTrue("Timed out waiting for $name ($lastState)", received)
            return (end - start) / 1_000_000.0
        }

        companion object {
            private val TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(8)
        }
    }
    private fun CodeEditor.selection(): Pair<Int, Int> = cursor.left to cursor.right

    private fun CodeEditor.historyActionEnabled(id: Int) = rootView.findViewById<View>(id)?.isEnabled == true

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    private fun click(panel: ViewGroup, label: Int) {
        val button = panel.descendants().single { it.contentDescription == app.getString(label) }
        assertTrue(button.isShown && button.isEnabled && button.performClick())
    }

    private fun containsAt(text: CharSequence, at: Int, expected: String): Boolean =
        at >= 0 && at + expected.length <= text.length && expected.indices.all { text[at + it] == expected[it] }

    private fun record(label: String, runs: List<Map<String, List<Double>>>, warmup: Boolean = false): Map<String, Stats> =
        runs.first().keys.associateWith { metric ->
            val samples = runs.flatMap { it.getValue(metric) }
            val sorted = samples.sorted()
            val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
            val stats = Stats(median, sorted[(sorted.size * 9 + 9) / 10 - 1], sorted.last())
            Log.i(TAG, "$label ${if (warmup) "warmup" else "measured"} $metric ${stats.describe()} ms " +
                "samples=[${samples.joinToString(",", transform = ::ms)}]")
            stats
        }

    private data class Stats(val median: Double, val p90: Double, val max: Double) {
        fun describe(): String = "median=${ms(median)} p90=${ms(p90)} max=${ms(max)}"
    }

    private data class Limit(val name: String, val stats: Stats, val typical: Int, val ceiling: Int)

    private enum class Format { YAML, BASE64, PLAIN, JSON }

    private fun fixture(format: Format, lines: Int): String {
        val domains = List(1300) { "cdn-$it.assets.example" }
        return buildString {
            if (format == Format.JSON) {
                appendLine("{\"rules\":[")
                appendLine(" {\"domain_suffix\":[\"$LONG_MARKER.example\",${domains.joinToString(",") { "\"$it\"" }}]},")
            } else if (format == Format.YAML) {
                appendLine("rules:")
                appendLine("  - [DOMAIN-SUFFIX, $LONG_MARKER.example, ${domains.joinToString(", ")}]")
            } else {
                appendLine("socks5://entry.example:1080#start")
                appendLine("socks5://entry.example:1080#$LONG_MARKER-${domains.joinToString("-")}")
            }
            for (row in 2 until lines - 1) {
                val suffix = if (row % 997 == 0) REPLACE_MARKER else "streaming"
                val host = "edge-$row.$suffix.example"
                when (format) {
                    Format.YAML -> appendLine("  - DOMAIN-SUFFIX,$host,PROXY")
                    Format.JSON -> appendLine(" {\"domain_suffix\":[\"$host\"],\"outbound\":\"proxy\"},")
                    else -> appendLine("socks5://$host:1080#edge-$row")
                }
            }
            when (format) {
                Format.YAML -> append("  - DOMAIN-SUFFIX,$TAIL_MARKER.example,DIRECT")
                Format.JSON -> append(" {\"domain_suffix\":[\"$TAIL_MARKER.example\"],\"outbound\":\"direct\"}]}")
                else -> append("socks5://$TAIL_MARKER.example:1080#end")
            }
        }
    }

    private companion object {
        const val TAG = "EditorPerf"
        const val LONG_MARKER = "editor-perf-long-line"
        const val TAIL_MARKER = "editor-perf-tail"
        const val REPLACE_MARKER = "editor-perf-old"
        const val REPLACEMENT = "editor-perf-replacement"

        fun ms(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
    }
}
