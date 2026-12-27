package io.nekohasekai.sagernet.ipinfo

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

internal object IpQueryDialog {
    private val cache = QueryResultCache()

    fun show(activity: AppCompatActivity, source: () -> QuerySource = { QueryNetwork { (activity as? MainActivity)?.connection?.service } }): LargeEditorSheet = with(activity) {
        val primary = getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val detect = QueryAction(this, primary).apply { display("检测") }
        val sheet = LargeEditorSheet(this, R.string.ip_query_title, null, alwaysExpanded = true, headerActions = detect)
        val scope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
        val root = column(); sheet.setBody(root)
        val edit = EditText(this).apply {
            setSingleLine(true); setHint(R.string.ip_query_search_hint); textSize = 15f; background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val go = queryText("→", 20f).apply {
            gravity = Gravity.CENTER; background = editorShape(primary, editorDp(28).toFloat())
            setTextColor(Color.WHITE); contentDescription = getString(R.string.ip_query_search); isFocusable = true
        }
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = editorCapsule(); setPadding(editorDp(12), 0, editorDp(3), 0)
            addView(ImageView(this@with).apply {
                setImageResource(R.drawable.ic_topbar_search); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setColorFilter(editorColor(R.color.surge_text_secondary))
            }, editorDp(24), editorDp(24))
            addView(edit, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = editorDp(5) }); addView(go, editorDp(50), editorDp(42))
        }, -1, editorDp(48))
        var searched: String? = null
        var foreground = true
        var refreshOnResume = false
        val report = column()
        val scroll = ScrollView(this).apply { addView(report) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = editorDp(8) })
        val returnToNode = QueryAction(this, primary)
        val exit = QueryExitSection(this); val entry = QueryEntrySection(this); val search = QuerySection(this)
        var net = source()
        var results = cache.forRoute(net.route)
        fun arrangeReport() {
            val manual = searched != null
            val sections = if (manual) {
                returnToNode.display(if (net.hasEntry) "返回当前节点" else "返回当前网络")
                listOf(returnToNode, search)
            } else if (net.hasEntry) listOf(exit, entry) else listOf(exit)
            if (report.childCount == sections.size && sections.indices.all { report.getChildAt(it) === sections[it] }) return
            report.removeAllViews()
            sections.forEach { report.addView(it) }
        }
        lateinit var tasks: QueryTasks<String>
        tasks = QueryTasks(scope, { detect.display("检测", tasks.isBusy) })
        fun render(container: QuerySection, title: String, section: ReportSection, compact: Boolean = false,
            manual: Boolean = false, pending: Boolean = false): Map<String, (AddressReport?) -> Unit> {
            val card = QueryReportCard(this@with, title, section.detail)
            section.notes.forEach(card::note)
            val slots = section.rows.associate { row -> row.ip to card.address(row.ip, compact, manual).also {
                if (!pending || row.attribution != null) it(row.attribution)
            } }
            container.render(card)
            return slots
        }
        fun lookup(target: QuerySource, manual: Boolean, host: suspend () -> String?, previous: ReportSection? = null, save: (ReportSection) -> Unit) {
            val container = if (manual) search else entry
            val title = if (manual) "搜索结果" else "入口 IP"
            val lookup = QueryReportLookup(previous)
            var slots = emptyMap<String, (AddressReport?) -> Unit>()
            container.message(title, "查询中…")
            // DNS simulation plus four-at-a-time IP attribution needs a batch-sized deadline.
            tasks.run(if (manual) "search" else "entry", 90_000L, {
                val final = lookup.snapshot()
                render(container, title, final, !manual, manual)
                if (final.rows.isNotEmpty()) save(final)
            }) {
                lookup.run(target, host(), manual, {
                    slots = render(container, title, it, !manual, manual, pending = true)
                    if (it.rows.isNotEmpty()) save(it)
                }, { ip, result ->
                    slots[ip]?.invoke(result)
                    if (result != null) save(lookup.snapshot())
                })
                val completed = lookup.snapshot()
                if (completed.rows.isNotEmpty()) save(completed)
            }
        }
        fun refreshReport(force: Boolean = false) {
            if (!foreground) {
                refreshOnResume = true
                return
            }
            refreshOnResume = false
            val target = net
            val data = results
            arrangeReport()
            val value = searched
            if (value != null) { lookup(target, true, { ReportAddress.host(value) }) {}; return }
            if (force) { data.exit = null; data.entry = null }
            val cached = data.exit
            if (cached != null) render(exit, target.selfTitle, cached) else {
                fun finish(s: ReportSection) { data.exit = s.takeIf { it.isCompleteAttribution() }; render(exit, target.selfTitle, s) }
                exit.message(target.selfTitle, "查询中…")
                tasks.run("exit", 23_000L, { finish(ReportSection(notes = listOf("本次检测失败（查询失败或超时）"))) }) {
                    val addr = target.report(null); currentCoroutineContext().ensureActive()
                    finish(if (addr == null) ReportSection(notes = listOf("本次未取得 IPX 落地报告")) else
                        ReportSection(rows = listOf(ReportRow(addr.ip, attribution = addr))))
                }
            }
            if (target.hasEntry) {
                val saved = data.entry
                if (saved?.isCompleteAttribution() == true && saved.notes.isEmpty()) render(entry, "入口 IP", saved, compact = true)
                else lookup(target, false, target::server, saved) { data.entry = it }
            }
        }
        fun syncRoute(): Boolean {
            val next = source()
            if (next.route == net.route && next.hasEntry == net.hasEntry) return false
            tasks.cancelAll()
            net = next
            results = cache.forRoute(next.route)
            searched = null
            edit.setText("")
            entry.resetMove()
            listOf(search, exit, entry).forEach { it.clear() }
            scroll.scrollTo(0, 0)
            return true
        }
        fun submit(value: String?) {
            syncRoute()
            tasks.cancelAll()
            searched = value
            if (value == null) edit.setText("")
            refreshReport()
            ViewCompat.getWindowInsetsController(edit)?.hide(WindowInsetsCompat.Type.ime())
            scroll.scrollTo(0, 0)
        }
        returnToNode.setOnClickListener { submit(null) }
        go.setOnClickListener { submit(edit.text.toString().trim().ifEmpty { null }) }
        edit.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { go.performClick(); true } else false
        }
        detect.setOnClickListener { val changedRoute = syncRoute(); refreshReport(force = !changedRoute) }
        val visibility = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    entry.resetMove()
                    refreshOnResume = tasks.isBusy
                    tasks.cancelAll()
                }
                Lifecycle.Event.ON_START -> if (!foreground) {
                    foreground = true
                    if (syncRoute() || refreshOnResume) refreshReport()
                }
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(visibility)
        sheet.setOnDismissListener { activity.lifecycle.removeObserver(visibility); scope.cancel() }
        sheet.show(); refreshReport()
        scope.launch { QueryRouteChanges.revisions.collect { if (syncRoute()) refreshReport() } }
        sheet
    }
}
