package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.GroupYamlSidebands
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ui.GroupDnsTargetPolicy.Target
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.widget.ContentSwap
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One editor for a group's DoH and Hosts, with the subscription DNS candidate picker shared. */
object PrivateDnsDialogHelper {
    private const val DIALOG_PADDING_DP = 20

    fun showForCurrentGroup(fragment: Fragment, hosts: Boolean = false, onSaved: (() -> Unit)? = null, groupId: Long? = null) {
        val activity = fragment.activity as? AppCompatActivity ?: return
        val owner = fragment.viewLifecycleOwnerLiveData.value ?: return
        val selectedId = groupId ?: DataStore.selectedGroup
        owner.lifecycleScope.launch {
            val selected = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.getById(selectedId)?.let { group ->
                    loadTarget(group, includeHosts = hosts, requireEligible = true)
                }
            }
            fun canShow() = fragment.viewLifecycleOwnerLiveData.value === owner && !activity.isFinishing && !activity.isDestroyed
            if (!canShow()) return@launch
            if (selected != null) {
                presentManagerDialog(activity, selected, hosts, autoInspectDns = false, onSaved = { _, _, _ -> onSaved?.invoke() })
                return@launch
            }
            showGroupChoices(activity, owner) { group ->
                if (canShow()) showGroupEditor(activity, group.id, hosts, autoInspectDns = false,
                    onSaved = { _, _, _ -> onSaved?.invoke() }, requireEligible = true)
            }
        }
    }

    private fun showGroupChoices(
        activity: AppCompatActivity, owner: LifecycleOwner, onChosen: (ProxyGroup) -> Unit,
    ) {
        val rows = candidateRows(activity)
        val picker = BottomChoiceSheet(
            activity, R.string.group_dns_manager_title, rows,
            subtitle = activity.getText(R.string.group_dns_manager_pick),
            anchor = activity.dnsSheetAnchor(),
            heightFraction = 0.84f,
            useLargeEditorMotion = true,
        )
        val status = AppCompatTextView(activity).apply {
            setText(R.string.group_dns_manager_searching_groups)
            setPadding(0, activity.editorDp(8), 0, activity.editorDp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        rows.addView(status)
        val observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { picker.dismiss() }
        }
        owner.lifecycle.addObserver(observer)
        picker.show()
        val discovery = owner.lifecycleScope.launch {
            val candidates = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.allGroups().filter { group ->
                    ensureActive()
                    try {
                        isAutoTarget(group)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // An unreadable snapshot must not prevent other local groups from appearing.
                        false
                    }
                }
            }
            if (!picker.isShowing) return@launch
            if (candidates.isEmpty()) {
                status.setText(R.string.group_dns_manager_no_groups)
                return@launch
            }
            rows.removeView(status)
            candidates.chunked(2).forEachIndexed { index, pair ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for ((column, group) in pair.withIndex()) {
                        addView(themePill(activity, group.displayName()).apply {
                            setOnClickListener {
                                picker.dismiss()
                                onChosen(group)
                            }
                        }, LinearLayout.LayoutParams(0, activity.editorDp(48), 1f).apply {
                            if (column == 0) marginEnd = activity.editorDp(8)
                        })
                    }
                    if (pair.size == 1) addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.editorDp(8) })
                row.alpha = 0f
                row.translationY = activity.editorDp(22).toFloat()
                row.animate().alpha(1f).translationY(0f).setDuration(220)
                    .setStartDelay(index.coerceAtMost(5) * 32L).setInterpolator(DecelerateInterpolator()).start()
            }
        }
        picker.setOnDismissListener {
            discovery.cancel()
            owner.lifecycle.removeObserver(observer)
        }
    }

    /** Shared gate for automatic entries. Explicit per-group editing does not use it. */
    internal fun isAutoTarget(group: ProxyGroup): Boolean = GroupDnsTargetPolicy.canPick(
        group, LocalGroupDnsSource.fromSnapshot(SubscriptionConfigStore.read(group.id)),
    ) { GroupDnsManagement.nodeAddresses(group.id) }

    /** Node-menu group choices already resolved by the caller; no discovery or filtering here. */
    internal fun showTargetChoices(
        activity: AppCompatActivity,
        title: Int,
        labels: Array<out CharSequence>,
        onChosen: (Int) -> Unit,
    ) {
        val rows = candidateRows(activity)
        val picker = BottomChoiceSheet(activity, title, rows, anchor = activity.dnsSheetAnchor())
        labels.forEachIndexed { index, label ->
            rows.addView(themePill(activity, label, filled = false).apply {
                wrapCandidate()
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minimumHeight = activity.editorDp(48)
                setOnClickListener {
                    picker.dismiss()
                    onChosen(index)
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        picker.show()
    }

    private fun AppCompatActivity.dnsSheetAnchor(): View? =
        if (this is MainActivity) activePageAppBar() else findViewById(R.id.appbar)

    /** Explicit per-group entry also permits manual editing on groups without a YAML source. */
    fun showManagerForGroup(
        activity: AppCompatActivity,
        groupId: Long,
        autoInspectDns: Boolean = false,
        onSaved: (() -> Unit)? = null,
    ) = showGroupEditor(activity, groupId, false, autoInspectDns, { _, _, _ -> onSaved?.invoke() })

    internal fun showManagerForReview(activity: AppCompatActivity, groupId: Long, isCurrent: () -> Boolean) =
        showGroupEditor(activity, groupId, false, false, null, isCurrent = isCurrent)

    internal fun showManagerForEditor(
        activity: AppCompatActivity,
        groupId: Long,
        editorSource: LocalGroupDnsSource?,
        baseline: GroupDnsManagement.RecoveredBaseline?,
        onSaved: (Boolean, Boolean, Long?) -> Unit,
    ) = showGroupEditor(activity, groupId, false, true, onSaved, editorSource, fromEditor = true, baseline = baseline)

    private fun showGroupEditor(
        activity: AppCompatActivity,
        groupId: Long,
        hosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: ((Boolean, Boolean, Long?) -> Unit)?,
        editorSource: LocalGroupDnsSource? = null,
        fromEditor: Boolean = false,
        requireEligible: Boolean = false,
        baseline: GroupDnsManagement.RecoveredBaseline? = null,
        isCurrent: (() -> Boolean)? = null,
    ) {
        activity.lifecycleScope.launch {
            val group = withContext(Dispatchers.IO) { SagerDatabase.groupDao.getById(groupId) } ?: return@launch
            val target = withContext(Dispatchers.IO) {
                loadTarget(group, editorSource, fromEditor, includeHosts = hosts, requireEligible = requireEligible)
            } ?: return@launch
            if (activity.isFinishing || activity.isDestroyed || isCurrent?.invoke() == false) return@launch
            presentManagerDialog(activity, target, hosts, autoInspectDns, onSaved, baseline)
        }
    }

    private class EditorTarget(
        val target: Target,
        val dns: ClashDnsCandidates.Profile?,
        val readHosts: () -> HostsTarget,
        val initialHosts: HostsTarget?,
    )

    private class HostsTarget(val text: String, val candidates: Map<String, List<String>>, val canSwap: Boolean)

    private fun loadTarget(
        group: ProxyGroup, editorSource: LocalGroupDnsSource? = null, fromEditor: Boolean = false,
        includeHosts: Boolean = true,
        requireEligible: Boolean = false,
    ): EditorTarget? {
        // The active editor view (including a link-only/empty draft) is authoritative.
        val source = if (fromEditor) editorSource else LocalGroupDnsSource.fromSnapshot(SubscriptionConfigStore.read(group.id))
        val addresses by lazy {
            if (fromEditor && !source?.inlineNodes.isNullOrEmpty()) checkNotNull(source).inlineNodes
            else GroupDnsManagement.nodeAddresses(group.id)
        }
        if (requireEligible && !GroupDnsTargetPolicy.canPick(group, source) { addresses }) return null
        val profile = source?.dnsCandidates(addresses)
        val override = group.dohOverride ?: group.manualNodeDns()
        val readHosts = {
            val inherited = GroupDnsManagement.inheritedHosts(group, source?.sidebands ?: GroupYamlSidebands.Empty)
            val hosts = group.hostsOverride ?: hostsText(inherited)
            val candidates = if (source == null || inherited.isEmpty()) emptyMap() else {
                GroupHosts.nodeRelevantHosts(inherited, addresses)
            }
            val runtimeHosts = AndroidConfigBuildEnvironment.groupHosts(group)
            HostsTarget(hosts, candidates, runtimeHosts.isNotEmpty())
        }
        val initialHosts = if (includeHosts) readHosts() else null
        val preview = if (override != null) "" else profile?.let(::localDnsPreview).orEmpty()
        val inherited = if (group.dohEnabled && group.type == GroupType.SUBSCRIPTION &&
            group.subscription?.autoAdoptNodeDns == true) group.subscription?.adoptedNodeDns.orEmpty() else ""
        return EditorTarget(Target(
            group,
            override ?: inherited,
            initialHosts?.text.orEmpty(),
            detectedDoh = preview,
            hasClashSource = source != null,
        ), profile, readHosts, initialHosts)
    }

    private fun hostsText(hosts: Map<String, List<String>>): String =
        if (hosts.isEmpty()) "" else GroupHosts.dump(hosts.mapValues { (_, values) ->
            if (values.size == 1) values.single() else values
        }).trimEnd()

    private fun candidateRows(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val padding = context.editorDp(DIALOG_PADDING_DP)
        setPaddingRelative(padding, context.editorDp(4), padding, context.editorDp(4))
    }

    private fun themePillColor(context: Context): Int =
        context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300)).let { colors ->
            try {
                colors.getColor(0, context.editorColor(R.color.large_editor_segment_selected))
            } finally {
                colors.recycle()
            }
        }

    private fun themePill(context: Context, label: CharSequence, filled: Boolean = true) = AppCompatButton(context).apply {
        text = label
        isAllCaps = false
        val touchWidth = context.editorDp(if (filled) 60 else 48)
        minimumWidth = touchWidth
        minWidth = touchWidth
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        textSize = 14f
        letterSpacing = 0f
        val ink = context.editorColor(R.color.large_editor_action_text)
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(ColorUtils.setAlphaComponent(ink, 97), ink),
        ))
        val radius = context.editorDp(30).toFloat()
        supportBackgroundTintList = null
        val ripple = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 30)),
            if (filled) editorShape(themePillColor(context), radius) else null,
            editorShape(Color.WHITE, radius),
        )
        // Give actions a visible capsule without shrinking their 48dp touch target.
        val inset = context.editorDp(6)
        background = if (filled) InsetDrawable(ripple, 0, inset, 0, inset) else ripple
        val pad = context.editorDp(if (filled) 14 else 10)
        setPaddingRelative(pad, 0, pad, 0)
    }

    internal fun managerTabs(activity: AppCompatActivity): GroupPillTabLayout =
        (LayoutInflater.from(activity).inflate(R.layout.group_dns_manager_tabs, null) as GroupPillTabLayout).apply {
            manualCentering = true
            for (label in listOf(R.string.group_dns_manager_doh, R.string.group_dns_manager_hosts)) {
                val tab = newTab()
                GroupTabPill.bindTab(tab, activity.getText(label))
                addTab(tab, false)
            }
        }

    internal fun GroupPillTabLayout.selectManagerTab(position: Int, animated: Boolean) {
        selectTab(getTabAt(position), false)
        // Material does not update the TabView's accessibility state with updateIndicator=false.
        for (index in 0 until tabCount) getTabAt(index)?.view?.isSelected = index == position
        if (animated && context.pageMotionEnabled()) animateSelection(position, 400L) else settleSelection(position)
    }

    private fun candidateSheet(
        activity: AppCompatActivity,
        title: Int,
        rows: LinearLayout,
        managerSheet: LargeEditorSheet?,
        actionsRow: View?,
        onClear: () -> Unit,
        onSmart: () -> Unit,
        onConfirm: () -> Unit,
    ) = BottomChoiceSheet(
        activity, title, rows, anchor = actionsRow ?: activity.dnsSheetAnchor(),
        heightFraction = if (managerSheet != null) 1f else 0.62f,
        confirmLabel = R.string.save, parentSheet = managerSheet,
        onClear = onClear, onSmart = onSmart,
        onConfirm = onConfirm,
    )

    private fun TextView.wrapCandidate() {
        setSingleLine(false)
        setHorizontallyScrolling(false)
        maxLines = Int.MAX_VALUE
        ellipsize = null
    }

    /**
     * Opens the ordered multi-select DNS candidate picker dialog for a parsed [ClashDnsCandidates.Profile].
     *
     * @param activity UI host for the candidate modal.
     * @param profile Parsed DNS candidate profile.
     * @param initialEndpoints Previously configured DNS endpoints (newline-separated).
     * @param onSelected Callback receiving the chosen ordered DNS endpoints (newline-separated).
     */
    internal fun showCandidatePickerDialog(
        activity: AppCompatActivity,
        profile: ClashDnsCandidates.Profile,
        initialEndpoints: String,
        manager: Boolean = false,
        suggestDefaults: Boolean = false,
        managerSheet: LargeEditorSheet? = null,
        actionsRow: View? = null,
        preserveSourceOrder: Boolean = false,
        localSelection: LocalDnsRowSelection? = null,
        onSelected: (String) -> Unit,
    ): BottomChoiceSheet {
        val context = activity
        val pad = dp2px(DIALOG_PADDING_DP)
        val container = candidateRows(context)

        fun addParagraph(text: CharSequence, isBold: Boolean = false): TextView =
            TextView(context).apply {
                wrapCandidate()
                this.text = text
                setTextColor(context.getColour(if (isBold) R.color.surge_text_primary else R.color.surge_text_secondary))
                textSize = if (isBold) 13.5f else 12.5f
                if (isBold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, pad / 4, 0, pad / 4)
            }.also(container::addView)

        if (!manager) addParagraph(context.getText(R.string.group_dns_candidates_help))
        if (profile.truncated) {
            addParagraph(context.getString(R.string.group_dns_candidates_truncated, profile.rows.size))
        }

        val selection = GroupDnsCandidateSelection(profile, initialEndpoints, suggestDefaults)
        val checkBoxes = ArrayList<Triple<Int, String, CheckBox>>()
        lateinit var picker: BottomChoiceSheet

        fun refreshOrderLabels() {
            val orderByEndpoint = selection.chosen.withIndex().associate { it.value to (it.index + 1) }
            for ((index, endpoint, checkBox) in checkBoxes) {
                val orderIndex = orderByEndpoint[endpoint]
                checkBox.isChecked = localSelection?.checked(index) ?: (orderIndex != null)
                checkBox.text = if (preserveSourceOrder || orderIndex == null) {
                    endpoint
                } else {
                    context.getString(R.string.group_dns_candidates_order, orderIndex, endpoint)
                }
            }
            picker.confirmButton?.isEnabled = localSelection?.canConfirm() ?: selection.canConfirm(allowEmpty = manager)
        }

        picker = candidateSheet(activity, R.string.group_dns_candidates_title, container, managerSheet, actionsRow,
            onClear = { if (localSelection != null) localSelection.clear() else selection.clear(); refreshOrderLabels() },
            onSmart = { if (localSelection != null) localSelection.selectSmart() else selection.selectSmart(); refreshOrderLabels() },
        ) {
            if (localSelection != null) {
                if (localSelection.canConfirm()) onSelected(localSelection.endpoints().joinToString("\n"))
            } else if (selection.canConfirm(allowEmpty = manager)) onSelected(selection.chosen.joinToString("\n"))
        }

        var previousCategory: ClashDnsCandidates.Category? = null
        fun addRow(index: Int) {
            val row = profile.rows[index]
            if (row.category != previousCategory) {
                addParagraph(row.category.key, isBold = true)
                previousCategory = row.category
            }
            row.policy?.let { addParagraph(context.getString(if (row.matchesNode && row.isNodePolicy)
                R.string.group_dns_candidates_matching_policy else R.string.group_dns_candidates_policy, it)) }
            val endpoint = row.selectable
            if (endpoint != null) {
                val box = CheckBox(context).apply {
                    background = null
                    wrapCandidate()
                    setTextColor(context.getColour(R.color.surge_text_primary))
                    setOnClickListener {
                        if (localSelection != null) localSelection.setChecked(index, isChecked)
                        else selection.setChecked(endpoint, isChecked)
                        refreshOrderLabels()
                    }
                }
                container.addView(box, LinearLayout.LayoutParams(-1, -2))
                checkBoxes.add(Triple(index, endpoint, box))
            } else {
                val reasonRes = when (row.status) {
                    ClashDnsCandidates.Status.SELF_REFERENCE -> R.string.group_dns_candidates_self
                    ClashDnsCandidates.Status.LOCAL -> R.string.group_dns_candidates_local
                    ClashDnsCandidates.Status.UNSUPPORTED -> R.string.group_dns_candidates_unsupported
                    ClashDnsCandidates.Status.UNSAFE -> R.string.group_dns_candidates_unsafe
                    else -> R.string.group_dns_candidates_invalid
                }
                val unavailableText = if (row.label == null) {
                    context.getText(reasonRes)
                } else {
                    context.getString(R.string.group_dns_candidates_unavailable, row.label, context.getText(reasonRes))
                }
                addParagraph(unavailableText)
            }
        }

        // Keep a single selection across pages, but only inflate the current page.
        val pageSize = ClashDnsCandidates.MAX_ROWS
        val indices = profile.rows.indices.filter { index ->
            val row = profile.rows[index]
            row.status != ClashDnsCandidates.Status.DISPLAY_ONLY || row.category == ClashDnsCandidates.Category.PROXY_POLICY
        }
        val headerCount = container.childCount
        fun showPage(start: Int) {
            container.removeViews(headerCount, container.childCount - headerCount)
            checkBoxes.clear()
            previousCategory = null
            val end = minOf(start + pageSize, indices.size)
            if (indices.size > pageSize) {
                val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                fun pageButton(label: Int, offset: Int) {
                    bar.addView(AppCompatButton(context).apply {
                        setText(label)
                        isEnabled = offset in indices.indices
                        setOnClickListener { showPage(offset) }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                pageButton(R.string.group_dns_candidates_previous, start - pageSize)
                bar.addView(TextView(context).apply { text = "${start + 1}–$end / ${indices.size}" })
                pageButton(R.string.group_dns_candidates_next, end)
                container.addView(bar)
            }
            for (position in start until end) addRow(indices[position])
            refreshOrderLabels()
            (container.parent as? View)?.scrollTo(0, 0)
        }
        showPage(0)
        return picker.apply { show() }
    }


    private fun presentManagerDialog(
        activity: AppCompatActivity,
        editorTarget: EditorTarget,
        showHosts: Boolean,
        autoInspectDns: Boolean,
        onSaved: ((Boolean, Boolean, Long?) -> Unit)?,
        baseline: GroupDnsManagement.RecoveredBaseline? = null,
    ) {
        val target = editorTarget.target
        val group = target.group
        val draft = GroupDnsEditorDraft(
            group.dohOverride ?: group.manualNodeDns(), target.doh, group.dohEnabled, group.hostsOverride, target.hosts,
        )
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val toggle = ReferenceSwitch(activity).apply {
            isChecked = draft.dohEnabled
            contentDescription = activity.getText(R.string.group_dns_manager_doh_enabled)
            setPadding(dp2px(2), 0, dp2px(2), 0)
        }
        var mapped = group.rewriteHosts
        val swap = MaterialButton(activity, null, R.attr.borderlessButtonStyle).apply {
            text = "⇆"
            contentDescription = activity.getText(R.string.group_dns_manager_swap)
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            minimumWidth = dp2px(48)
            minWidth = dp2px(48)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp2px(48), -2)
        }
        val groupLabel = TextView(activity).apply {
            text = activity.getString(R.string.group_dns_manager_current, group.displayName())
            textSize = 14f
        }
        val tabControl = FrameLayout(activity).apply {
            addView(toggle, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(swap, FrameLayout.LayoutParams(activity.editorDp(48), -2, Gravity.CENTER))
        }
        val controlMotion = ContentSwap(tabControl)
        root.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp2px(48)
            addView(groupLabel, LinearLayout.LayoutParams(0, -2, 1f))
            addView(tabControl, LinearLayout.LayoutParams(activity.editorDp(52), -2))
        })

        val actionHeight = activity.editorDp(48)
        val tabs = managerTabs(activity)
        val detect = themePill(activity, activity.getText(R.string.group_dns_manager_detect)).apply {
            contentDescription = activity.getText(R.string.group_dns_manager_detect)
        }
        val config = themePill(activity, activity.getText(R.string.subscription_config_card_btn)).apply {
            visibility = if (activity is SubscriptionConfigActivity) View.GONE else View.VISIBLE
            contentDescription = activity.getText(R.string.subscription_config_view_edit)
        }
        val actionButtons = LinearLayout(activity).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            for (action in listOf(detect, config)) {
                addView(action, LinearLayout.LayoutParams(-2, actionHeight).apply { marginStart = dp2px(6) })
            }
        }
        val actionsRow = object : LinearLayout(activity) {
            init {
                addView(tabs, LayoutParams(-2, actionHeight).apply { gravity = Gravity.START })
                addView(actionButtons, LayoutParams(-1, -2))
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                tabs.measure(free, MeasureSpec.makeMeasureSpec(actionHeight, MeasureSpec.EXACTLY))
                actionButtons.measure(free, free)
                val stacked = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                    tabs.measuredWidth + actionButtons.measuredWidth > MeasureSpec.getSize(widthMeasureSpec)
                val targetOrientation = if (stacked) VERTICAL else HORIZONTAL
                if (orientation != targetOrientation) {
                    orientation = targetOrientation
                    // Keep the tabs last in the stacked layout so the picker can sit just below them.
                    bringChildToFront(if (stacked) tabs else actionButtons)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        root.addView(actionsRow, LinearLayout.LayoutParams(-1, -2))

        val manualDnsNotice = group.manualNodeDns()?.let {
            TextView(activity).apply {
                wrapCandidate()
                setText(R.string.group_dns_manager_manual_priority)
                textSize = 12f
                setPadding(0, dp2px(8), 0, 0)
            }.also(root::addView)
        }
        val previewNotice = TextView(activity).apply {
            wrapCandidate()
            setText(R.string.group_dns_manager_preview)
            textSize = 12f
            setPadding(0, dp2px(8), 0, 0)
        }.also(root::addView)

        val dialog = LargeEditorSheet(
            activity,
            R.string.group_dns_manager_title,
            activity.dnsSheetAnchor(),
            centerTitle = true,
            alwaysExpanded = true,
        )
        val input = dialog.input.apply {
            typeface = Typeface.MONOSPACE
            textSize = 14f
        }
        val save = dialog.save
        dialog.setDetails(root)

        var hostsTab = showHosts
        var rendering = false
        var busy = false
        var swapping = false
        var savedHostsAvailable: Boolean? = editorTarget.initialHosts?.canSwap
        var hostsLoad: Job? = null
        var hostsCandidates = editorTarget.initialHosts?.candidates
        var candidatePicker: BottomChoiceSheet? = null
        config.setOnClickListener {
            dialog.endEditing()
            activity.startActivity(SubscriptionConfigActivity.intent(activity, group.id, focusDns = true))
        }

        fun renderActions() {
            dialog.trash.isEnabled = !busy && (!hostsTab || hostsLoad == null)
            save.isEnabled = !busy && (draft.hasChanges || !hostsTab && draft.doh.isPreview)
            previewNotice.visibility = if (!hostsTab && draft.doh.isPreview) View.VISIBLE else View.GONE
            detect.visibility = if (target.hasClashSource) View.VISIBLE else View.GONE
            detect.isEnabled = !busy && target.hasClashSource && (!hostsTab || hostsLoad == null)
            config.isEnabled = !busy
            input.isEnabled = !busy && (!hostsTab || hostsLoad == null)
            for (index in 0 until tabs.tabCount) tabs.getTabAt(index)?.view?.isEnabled = !busy
            toggle.isEnabled = !busy && !hostsTab
            swap.isEnabled = hostsTab && !busy && (mapped || savedHostsAvailable == true)
            ViewCompat.setStateDescription(swap, activity.getString(
                if (mapped) R.string.group_dns_manager_mapping_on else R.string.group_dns_manager_mapping_off,
            ))
            dialog.setDismissEnabled(!busy)
        }

        fun showTab(isHosts: Boolean) {
            if (!isHosts && (autoInspectDns || target.doh.isEmpty())) draft.doh.autofill(target.detectedDoh)
            val changedTab = hostsTab != isHosts
            hostsTab = isHosts
            if (changedTab) tabs.selectManagerTab(if (isHosts) 1 else 0, animated = true)
            rendering = true
            val outgoing = if (isHosts) toggle else swap
            val incoming = if (isHosts) swap else toggle
            fun selectControl() {
                outgoing.visibility = View.INVISIBLE
                incoming.visibility = View.VISIBLE
            }
            // Same-tab data refreshes must not interrupt a switch already in flight.
            if (changedTab) controlMotion.change(outgoing, incoming, animate = activity.pageMotionEnabled(),
                update = ::selectControl) else selectControl()
            manualDnsNotice?.visibility = if (isHosts) View.GONE else View.VISIBLE
            input.hint = activity.getText(if (isHosts) R.string.group_dns_manager_hosts_hint else R.string.group_dns_manager_doh_hint)
            val text = if (isHosts) draft.hosts.text else draft.doh.text
            if (changedTab || !TextUtils.equals(input.text, text)) {
                dialog.replaceDraft(text)
                input.error = null
            }
            rendering = false
            renderActions()
        }
        tabs.onGroupTap = { position ->
            val isHosts = position == 1
            if (!busy && hostsTab != isHosts) {
                dialog.endEditing()
                showTab(isHosts)
                if (isHosts && hostsCandidates == null && hostsLoad == null) {
                    // Publish the busy marker before the coroutine can finish on Main.immediate.
                    val load = activity.lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        try {
                            val hosts = withContext(Dispatchers.IO) { editorTarget.readHosts() }
                            hostsCandidates = hosts.candidates
                            savedHostsAvailable = hosts.canSwap
                            draft.hosts.markSaved(hosts.text, group.hostsOverride)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            hostsCandidates = emptyMap()
                        } finally {
                            hostsLoad = null
                            if (dialog.isShowing && hostsTab) showTab(true)
                        }
                    }
                    hostsLoad = load
                    renderActions()
                    load.start()
                }
            }
        }
        input.doAfterTextChanged {
            if (!rendering) {
                input.error = null
                (if (hostsTab) draft.hosts else draft.doh).edit(it.toString())
                renderActions()
            }
        }
        toggle.setOnCheckedChangeListener { _, checked ->
            draft.dohEnabled = checked
            renderActions()
        }
        groupLabel.setOnClickListener { if (!hostsTab && !busy) toggle.performClick() }
        dialog.trash.setOnClickListener {
            dialog.endEditing()
            (if (hostsTab) draft.hosts else draft.doh).clear()
            showTab(hostsTab)
        }
        dialog.setOnDismissListener {
            candidatePicker?.dismiss()
            hostsLoad?.cancel()
        }
        tabs.selectManagerTab(if (hostsTab) 1 else 0, animated = false)
        showTab(hostsTab)
        dialog.show()

        fun <T> runChange(failure: Int, change: suspend () -> T, completed: (T) -> Unit) {
            busy = true
            renderActions()
            activity.lifecycleScope.launch {
                val result = try {
                    change()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (dialog.isShowing) {
                        when (e) {
                            is GroupDnsManagement.InvalidDns -> {
                                showTab(false)
                                input.error = activity.getString(R.string.group_dns_manager_invalid_doh, e.lineNumber)
                            }
                            is GroupDnsManagement.InvalidHosts -> {
                                showTab(true)
                                input.error = activity.getText(R.string.group_dns_manager_invalid_hosts)
                            }
                            else -> dialog.showNotice(failure)
                        }
                    }
                    return@launch
                } finally {
                    busy = false
                    if (dialog.isShowing) renderActions()
                }
                if (dialog.isShowing) completed(result)
            }
        }
        swap.setOnClickListener {
            if (busy || swapping) return@setOnClickListener
            // No busy render or draft replacement: only the saved card display is changing.
            swapping = true
            activity.lifecycleScope.launch {
                try {
                    mapped = GroupDnsManagement.swapHosts(group.id)
                    if (dialog.isShowing) {
                        renderActions()
                        dialog.showNotice(if (mapped) R.string.group_dns_manager_mapping_on
                            else R.string.group_dns_manager_mapping_off)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (dialog.isShowing) dialog.showNotice(R.string.group_dns_manager_swap_failed)
                } finally {
                    swapping = false
                }
            }
        }
        save.setOnClickListener {
            if (busy || swapping) return@setOnClickListener
            if (!hostsTab) draft.doh.acceptPreview()
            if (!draft.hasChanges) return@setOnClickListener
            val overrideDoh = draft.doh.overrideChange
            val overrideHosts = draft.hosts.overrideChange
            val enabled = draft.enabledChange
            runChange(R.string.group_dns_manager_save_failed, {
                GroupDnsManagement.save(group.id, overrideDoh, enabled, overrideHosts, baseline)
            }, { revision ->
                dialog.dismiss()
                onSaved?.invoke(overrideDoh != null, overrideHosts != null, revision)
            })
        }

        fun detectCandidates() {
            if (busy || !target.hasClashSource || candidatePicker?.isShowing == true) return
            dialog.endEditing()
            if (hostsTab) {
                val candidates = hostsCandidates.orEmpty()
                if (candidates.isEmpty()) {
                    dialog.showNotice(R.string.group_dns_manager_empty_candidates)
                    return
                }
                val current = runCatching { GroupHosts.parseHosts(draft.hosts.text) }.getOrElse {
                    dialog.showNotice(R.string.group_dns_manager_save_failed)
                    return
                }
                val checked = if (draft.hosts.shouldDefaultPolicies) null else current.keys
                candidatePicker = showHostsCandidatePicker(activity, candidates, checked, dialog, actionsRow) { selection ->
                    if (!dialog.isShowing) return@showHostsCandidatePicker
                    val merged = GroupDnsManagement.mergeDetectedHosts(current, candidates, selection)
                    val mergedText = hostsText(merged)
                    draft.hosts.select(mergedText, selection)
                    runChange(R.string.group_dns_manager_save_failed, {
                        GroupDnsManagement.save(group.id, null, null, mergedText, baseline)
                    }) { revision ->
                        draft.hosts.markSaved(mergedText, mergedText)
                        dialog.showNotice(R.string.group_dns_manager_saved)
                        onSaved?.invoke(false, true, revision)
                        showTab(hostsTab)
                    }
                }
            } else {
                val profile = editorTarget.dns?.takeIf { source ->
                    source.rows.any { it.selectable != null || it.category == ClashDnsCandidates.Category.PROXY_POLICY }
                } ?: run {
                    dialog.showNotice(R.string.group_dns_manager_empty_candidates)
                    return
                }
                val local = runCatching { LocalDnsRowSelection(profile, draft.doh.text, draft.doh.shouldDefaultPolicies) }
                    .getOrElse { dialog.showNotice(R.string.group_dns_manager_save_failed); return }
                candidatePicker = showCandidatePickerDialog(activity, profile, "",
                    manager = true, suggestDefaults = draft.doh.canAutofill, managerSheet = dialog,
                    actionsRow = actionsRow, preserveSourceOrder = true, localSelection = local,
                ) { text ->
                    if (!dialog.isShowing) return@showCandidatePickerDialog
                    val choices = text.lineSequence().filter(String::isNotEmpty).toSet()
                    val selected = runCatching {
                        local.editorText()
                    }.getOrElse {
                        dialog.showNotice(R.string.group_dns_manager_save_failed)
                        return@showCandidatePickerDialog
                    }
                    draft.doh.select(selected, choices)
                    runChange(R.string.group_dns_manager_save_failed, {
                        GroupDnsManagement.saveDetectedDoh(group.id, selected)
                    }) {
                        draft.doh.markSaved(selected, selected)
                        dialog.showNotice(R.string.group_dns_manager_saved)
                        onSaved?.invoke(true, false, null)
                        showTab(hostsTab)
                    }
                }
            }
            candidatePicker?.let { picker ->
                picker.setOnDismissListener { if (candidatePicker === picker) candidatePicker = null }
            }
        }
        detect.setOnClickListener { detectCandidates() }
    }

    internal fun showHostsCandidatePicker(
        activity: AppCompatActivity,
        candidates: Map<String, List<String>>,
        previouslySelected: Set<String>?,
        managerSheet: LargeEditorSheet,
        actionsRow: View,
        onSelected: (Set<String>) -> Unit,
    ): BottomChoiceSheet {
        val container = candidateRows(activity)
        val chosen = (previouslySelected?.intersect(candidates.keys) ?: candidates.keys).toMutableSet()
        val checkBoxes = ArrayList<CheckBox>()
        for ((name, values) in candidates) {
            container.addView(CheckBox(activity).apply {
                background = null
                wrapCandidate()
                text = hostsText(mapOf(name to values))
                isChecked = name in chosen
                setOnCheckedChangeListener { _, checked -> if (checked) chosen.add(name) else chosen.remove(name) }
                checkBoxes.add(this)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        return candidateSheet(activity, R.string.group_dns_manager_hosts_candidates, container, managerSheet, actionsRow,
            onClear = { checkBoxes.forEach { it.isChecked = false } },
            onSmart = { checkBoxes.forEach { it.isChecked = true } },
        ) {
            onSelected(chosen.toSet())
        }.apply { show() }
    }
}
