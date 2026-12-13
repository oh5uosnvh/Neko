package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.shape.ShapeAppearanceModel
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Match
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.canAnimateContent

internal fun duplicateGroupInk(context: Context): Int =
    if (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES) Color.WHITE else Color.BLACK

private const val MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT

private fun Context.dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
internal fun String.duplicateGroupDisplayName(): String =
    if (DataStore.hideNodeAddress) AddressRedactor.scrub(this) else this

private fun Context.label(size: Float) = TextView(this).apply {
    textSize = size
    setTextColor(ContextCompat.getColor(context, R.color.surge_text_primary))
    gravity = Gravity.CENTER_VERTICAL
}

internal fun duplicateGroupSeparator(context: Context) = context.label(24f).apply {
    text = "⇅"
    gravity = Gravity.CENTER
    setTypeface(typeface, Typeface.BOLD)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    minimumHeight = context.dp(32)
}

/** Keeps the ordinary Group RecyclerView mounted; the review owns its own lists and toolbar. */
internal class DuplicateGroupReviewViews(
    private val normalList: RecyclerView,
    private val normalToolbar: Toolbar,
    private val session: DuplicateGroupSession,
    private val createDetailAdapter: (Match) -> RecyclerView.Adapter<*>,
    delete: (Match) -> Unit,
) {
    private val context = normalList.context
    private val canvasColor = ContextCompat.getColor(context, R.color.surge_canvas)
    private val summaries = SummaryAdapter(session::openDetail, delete)
    private val summaryList = makeList(R.id.duplicate_group_result_list).apply {
        adapter = summaries
        itemAnimator = GroupSearchAnimator({ canAnimateContent() && context.pageMotionEnabled() }, { false }, { true })
    }
    val detailList = makeList(R.id.duplicate_group_detail_list)
    private val message = context.label(16f).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val scanningLabel = context.label(16f).apply {
        gravity = Gravity.CENTER
        setText(R.string.duplicate_group_scanning)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val retry = MaterialButton(context).apply {
        id = R.id.duplicate_group_rescan
        shapeAppearanceModel = shapeAppearanceModel.toBuilder()
            .setAllCornerSizes(ShapeAppearanceModel.PILL).build()
        setText(R.string.duplicate_group_rescan)
        setOnClickListener { if (session.state.value.result != DuplicateGroupSession.Result.Scanning) session.rescan() }
    }
    private val resultRow = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(message, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(retry, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
    }
    private val status = FrameLayout(context).apply {
        id = R.id.duplicate_group_status
        setPaddingRelative(context.dp(24), 0, context.dp(24), normalList.paddingBottom)
        addView(resultRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        addView(scanningLabel, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }
    private val listHost = normalList.parent as FrameLayout
    private val normalPane = FrameLayout(context).apply {
        // Keep the normal list and its search-empty label together, with their layout params.
        while (listHost.childCount > 0) {
            val child = listHost.getChildAt(0)
            listHost.removeViewAt(0)
            addView(child)
        }
    }
    private val body = MotionViewport(context).apply {
        for (pane in listOf(normalPane, summaryList, detailList, status)) {
            pane.setBackgroundColor(canvasColor)
            addView(pane, MATCH_PARENT, MATCH_PARENT)
        }
    }
    init { listHost.addView(body, MATCH_PARENT, MATCH_PARENT) }

    private val toolbarSlot = MotionViewport(context)
    val toolbar: Toolbar = (normalToolbar.parent as ViewGroup).let { appBar ->
        // Inflate under the same toolbar theme as the app bar; preserve the normal instance and menu.
        val wrapper = android.view.LayoutInflater.from(context).inflate(R.layout.layout_appbar, appBar, false) as ViewGroup
        val reviewBar = wrapper.findViewById<Toolbar>(R.id.toolbar)
        wrapper.removeView(reviewBar)
        reviewBar.id = R.id.duplicate_group_toolbar
        val index = appBar.indexOfChild(normalToolbar)
        val params = normalToolbar.layoutParams
        val normalHeight = params.height
        val reviewHeight = reviewBar.layoutParams.height
        appBar.removeViewAt(index)
        toolbarSlot.addView(normalToolbar, MATCH_PARENT, normalHeight)
        toolbarSlot.addView(reviewBar, MATCH_PARENT, reviewHeight)
        // The search row is a sibling. Collapse this slot when both toolbars are gone.
        appBar.addView(toolbarSlot, index, params.apply { height = WRAP_CONTENT })
        reviewBar
    }
    private var content: View = normalPane
    private var rendered = false
    private var adapterMatch: Match? = null
    private var lastMatches: List<Match>? = null
    private var motion: ValueAnimator? = null
    // Incoming alpha reaches 1 before its scale settles and touch interception ends.
    val isTransitionRunning: Boolean get() = motion != null
    private var settleMotion: (() -> Unit)? = null
    private var pendingRender: (() -> Unit)? = null
    private var scanningStatus: Boolean? = null
    private var statusMotion: ValueAnimator? = null
    private var summaryAnchor: DuplicateGroupSession.Anchor? = null

    // AsyncListDiffer may discard an uncommitted delete when Undo submits a newer list.
    // Hold only visible removals, through their actual layout/animation, not for a timer.
    private var exitGeneration = 0L
    private var awaitingExit = false
    private var afterExit: (() -> Unit)? = null

    private fun cancelExitWait() {
        exitGeneration++
        awaitingExit = false
        afterExit = null
    }

    fun render(state: DuplicateGroupSession.State, searchOpen: Boolean, animate: Boolean = true) {
        // While Configuration owns the screen, keep detail mounted in the retained fragment.
        val showReview = state.showResults || state.detail != null
        val detail = state.detail
        val result = state.result
        val matches = (result as? DuplicateGroupSession.Result.Ready)?.matches.orEmpty()
        val reviewList = state.showResults && detail == null && result is DuplicateGroupSession.Result.Ready
        val canWait = reviewList && content === summaryList && animate &&
            summaryList.canAnimateContent() && context.pageMotionEnabled()
        if (!canWait && awaitingExit) cancelExitWait()
        val alreadyWaiting = awaitingExit
        if (canWait && !awaitingExit && lastMatches !== matches && summaryList.childCount != 0) {
            val retained = matches.mapTo(HashSet()) { it.primary.id }
            awaitingExit = (0 until summaryList.childCount).any {
                summaryList.getChildItemId(summaryList.getChildAt(it)) !in retained
            }
        }
        if (awaitingExit) afterExit = { render(state, searchOpen, animate) }
        // The last removed holder still needs a visible parent until its exit completes.
        val next = when {
            !showReview -> normalPane
            detail != null -> detailList
            matches.isNotEmpty() || awaitingExit -> summaryList
            else -> status
        }
        val from = content
        if (motion != null && from !== next && depth(from) == depth(next)) {
            // A fast scan can finish before the review pane arrives. Let that slide finish.
            pendingRender = { render(state, searchOpen, animate = false) }
            return
        }
        pendingRender = null
        val changed = !rendered || from !== next
        if (changed) finishMotion()
        if (from === summaryList && next === detailList) saveSummaryAnchor()
        content = next
        if (showReview && !alreadyWaiting && lastMatches !== matches) {
            lastMatches = matches
            if (result == DuplicateGroupSession.Result.Scanning) summaryAnchor = null
            val generation = exitGeneration
            summaries.submitList(matches) {
                restoreSummaryAnchor()
                // The commit callback precedes RecyclerView's layout and animation dispatch.
                if (awaitingExit && generation == exitGeneration) summaryList.doOnPreDraw {
                    summaryList.itemAnimator?.isRunning {
                        if (awaitingExit && generation == exitGeneration) {
                            val renderLatest = afterExit
                            cancelExitWait()
                            renderLatest?.invoke()
                        }
                    }
                }
            }
        }
        if (detail != null && adapterMatch !== detail) {
            adapterMatch = detail
            detailList.adapter = createDetailAdapter(detail)
            detailList.scrollToPosition(0)
        }
        summaries.setActionsBlocked(state.deleting || state.refreshing, summaryList)
        if (next === status) {
            val scanning = result == DuplicateGroupSession.Result.Scanning
            if (!scanning) message.setText(if (result == DuplicateGroupSession.Result.Failed)
                R.string.duplicate_group_scan_failed else R.string.duplicate_group_empty)
            // On rescan leave the entire old row intact until its exit has drawn.
            if (!scanning) retry.isVisible = result is DuplicateGroupSession.Result.Ready
            retry.isClickable = !scanning && retry.isVisible
            showScanningStatus(scanning, animate && from === status && status.canAnimateContent() && context.pageMotionEnabled())
        } else {
            stopStatusMotion()
            scanningStatus = null
        }
        if (showReview) {
            toolbar.setTitle(if (detail == null) R.string.duplicate_group_title else R.string.duplicate_group_detail_title)
            if (toolbar.navigationIcon == null) toolbar.navigationIcon = context.reviewIcon(R.drawable.baseline_arrow_back_24)
            toolbar.setNavigationContentDescription(R.string.duplicate_group_back)
            toolbar.setNavigationOnClickListener {
                if (detail == null) session.dismissResults() else session.closeDetail()
            }
            toolbar.menu.findItem(R.id.action_duplicate_group_delete_all)?.apply {
                isVisible = detail == null && matches.isNotEmpty()
                isEnabled = !state.deleting && !state.refreshing
            }
        }
        if (!changed) return
        val fromDepth = depth(from)
        val nextDepth = depth(next)
        // A scan status update stays on the same page. Only route changes use page motion.
        val durationMs = if (animate && rendered && fromDepth != nextDepth && from.canAnimateContent())
            context.pageTransitionDurationMs() else 0
        rendered = true
        val crossingReview = from === normalPane || next === normalPane
        val normalBar = normalToolbar.takeUnless { searchOpen }
        val outgoing = listOfNotNull(from, if (crossingReview) {
            if (showReview) normalBar else toolbar
        } else null)
        val entering = listOfNotNull(next, if (crossingReview) {
            if (showReview) toolbar else normalBar
        } else null)
        next.isVisible = true
        if (next === summaryList) restoreSummaryAnchor()
        val settle = {
            for (pane in listOf(normalPane, summaryList, detailList, status)) pane.isVisible = pane === next
            normalToolbar.isVisible = !showReview && !searchOpen
            toolbar.isVisible = showReview
            if (detail == null && adapterMatch != null) {
                // The live exiting RecyclerView must keep its cards until it is offscreen.
                detailList.adapter = null
                adapterMatch = null
            }
            if (!showReview) {
                summaryAnchor = null
                lastMatches = null
                summaries.submitList(emptyList())
            }
        }
        if (durationMs == 0) settle() else swap(outgoing, entering, durationMs, settle)
    }

    private fun depth(pane: View) = when (pane) {
        normalPane -> 0
        detailList -> 2
        else -> 1
    }

    private fun showScanningStatus(scanning: Boolean, animate: Boolean) {
        val previous = scanningStatus
        if (previous == scanning) return
        stopStatusMotion()
        scanningStatus = scanning
        if (!animate || previous == null) {
            settleStatus(scanning)
            return
        }
        val outgoing = if (previous) scanningLabel else resultRow
        val incoming = if (scanning) scanningLabel else resultRow
        val animator = ValueAnimator.ofFloat(0f, (ContentMotion.EXIT_MS + ContentMotion.ENTER_MS).toFloat()).apply {
            // Scan status is an inline indicator, not a page change.
            duration = ContentMotion.EXIT_MS + ContentMotion.ENTER_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val elapsed = it.animatedValue as Float
                if (elapsed < ContentMotion.EXIT_MS) {
                    val remaining = 1f - ContentMotion.easing.getInterpolation(elapsed / ContentMotion.EXIT_MS)
                    ContentMotion.apply(outgoing, remaining)
                } else {
                    if (outgoing.visibility != View.INVISIBLE) outgoing.visibility = View.INVISIBLE
                    val revealed = ContentMotion.easing.getInterpolation((elapsed - ContentMotion.EXIT_MS) / ContentMotion.ENTER_MS)
                    ContentMotion.apply(incoming, revealed)
                    if (incoming.visibility != View.VISIBLE) incoming.visibility = View.VISIBLE
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (statusMotion === animation) {
                        statusMotion = null
                        settleStatus(scanning)
                    }
                }
            })
        }
        statusMotion = animator
        animator.start()
    }

    private fun settleStatus(scanning: Boolean) {
        ContentMotion.apply(resultRow, 1f)
        ContentMotion.apply(scanningLabel, 1f)
        resultRow.visibility = if (scanning) View.INVISIBLE else View.VISIBLE
        scanningLabel.visibility = if (scanning) View.VISIBLE else View.INVISIBLE
    }

    private fun stopStatusMotion() {
        val previous = statusMotion ?: return
        statusMotion = null
        previous.cancel()
        scanningStatus?.let(::settleStatus)
    }

    private fun swap(outgoing: List<View>, entering: List<View>, durationMs: Int, settle: () -> Unit) {
        val from = outgoing.filter { it.isVisible }
        val to = entering
        val original = (from + to).associateWith { UiPageMotion.ViewState(it) }
        val top = from.associateWith { it.translationZ }
        val accessibility = from.associateWith { it.importantForAccessibility }
        from.forEach {
            val list = if (it === normalPane) normalList else it as? RecyclerView
            list?.stopScroll()
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        top.forEach { (view, z) -> view.translationZ = z + 1f }
        body.blockTouches = true
        toolbarSlot.blockTouches = true
        fun place(fraction: Float) {
            original.forEach { (view, state) -> state.apply(view, view in to, fraction) }
        }
        place(0f)
        to.forEach { it.isVisible = true }
        settleMotion = {
            settle()
            original.forEach { (view, state) -> state.restore(view) }
            top.forEach { (view, z) -> view.translationZ = z }
            accessibility.forEach { (view, mode) -> view.importantForAccessibility = mode }
            body.blockTouches = false
            toolbarSlot.blockTouches = false
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { place(it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (motion === animation) finishMotion()
                }
            })
        }
        motion = animator
        animator.start()
    }

    fun finishMotion() {
        val previous = motion
        motion = null
        previous?.cancel()
        val settle = settleMotion
        settleMotion = null
        settle?.invoke()
        val pending = pendingRender
        pendingRender = null
        pending?.invoke()
    }

    fun close() {
        cancelExitWait()
        stopStatusMotion()
        finishMotion()
        if (content === summaryList) saveSummaryAnchor()
        summaryList.adapter = null
        detailList.adapter = null
        body.removeView(summaryList)
        body.removeView(detailList)
        body.removeView(status)
        toolbarSlot.removeView(toolbar)
    }

    private class MotionViewport(context: Context) : FrameLayout(context) {
        var blockTouches = false
        override fun onInterceptTouchEvent(ev: MotionEvent) = blockTouches || super.onInterceptTouchEvent(ev)
        override fun onTouchEvent(event: MotionEvent) = blockTouches || super.onTouchEvent(event)
    }

    private fun makeList(id: Int) = RecyclerView(context).apply {
        this.id = id
        layoutManager = LinearLayoutManager(context)
        val padding = context.dp(8)
        setPaddingRelative(padding, padding, padding,
            context.resources.getDimensionPixelSize(R.dimen.route_group_list_bottom_padding))
        clipToPadding = false
        itemAnimator?.changeDuration = 0L
        // The normal list handles its own insets. Review lists are siblings, not overlays on its adapter.
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            val base = context.resources.getDimensionPixelSize(R.dimen.route_group_list_bottom_padding)
            view.setPaddingRelative(padding, padding, padding, base + bottom)
            insets
        }
    }

    private fun saveSummaryAnchor() {
        val layout = summaryList.layoutManager as LinearLayoutManager
        val position = layout.findFirstVisibleItemPosition()
        val row = layout.findViewByPosition(position) ?: return
        summaryAnchor = DuplicateGroupSession.Anchor(position, layout.getDecoratedTop(row) - summaryList.paddingTop)
        session.anchor = summaryAnchor
    }

    private fun restoreSummaryAnchor() {
        val layout = summaryList.layoutManager as LinearLayoutManager
        val anchor = summaryAnchor ?: session.anchor ?: return
        if (content !== summaryList || anchor.position !in 0 until summaries.itemCount) return
        layout.scrollToPositionWithOffset(anchor.position, anchor.offset)
        summaryAnchor = null
        session.anchor = null
    }
}

private class SummaryHolder(val card: MaterialCardView, edit: (Match) -> Unit, delete: (Match) -> Unit) :
    RecyclerView.ViewHolder(card) {
    private val context = card.context
    private val primary = context.label(17f).apply {
        id = R.id.duplicate_group_primary
        setTypeface(typeface, Typeface.BOLD)
        // No pill truncation: the full name wraps before the fixed-size actions.
    }
    private val duplicates = context.label(14f).apply { id = R.id.duplicate_group_names }
    private var match: Match? = null
    private val pencil = action(R.id.duplicate_group_edit, R.drawable.ic_image_edit, R.string.duplicate_group_detail_title, edit)
    private val trash = action(R.id.duplicate_group_delete, R.drawable.ic_action_delete, R.string.duplicate_group_delete, delete)

    init {
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = context.dp(12)
            setPaddingRelative(padding, 0, context.dp(4), padding)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(primary, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pencil, context.dp(48), context.dp(48))
                addView(trash, context.dp(48), context.dp(48))
            }, MATCH_PARENT, WRAP_CONTENT)
            addView(duplicateGroupSeparator(context), MATCH_PARENT, WRAP_CONTENT)
            addView(duplicates, MATCH_PARENT, WRAP_CONTENT)
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun action(id: Int, icon: Int, description: Int, click: (Match) -> Unit) =
        AppCompatImageButton(context).apply {
            this.id = id
            setImageDrawable(context.reviewIcon(icon))
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            if (ripple.resourceId != 0) setBackgroundResource(ripple.resourceId)
            contentDescription = context.getString(description)
            setOnClickListener { match?.let(click) }
        }

    fun bind(match: Match, deleting: Boolean) {
        this.match = match
        primary.text = match.primary.name.duplicateGroupDisplayName()
        val copies = match.duplicates.size
        val count = context.resources.getQuantityString(R.plurals.duplicate_group_copies, copies, copies)
        val names = match.duplicates.joinToString(" | ") { it.name.duplicateGroupDisplayName() }
        duplicates.text = context.getString(R.string.duplicate_group_summary, count, names)
        setActionsBlocked(deleting)
    }

    fun setActionsBlocked(deleting: Boolean) {
        pencil.isEnabled = !deleting
        trash.isEnabled = !deleting
    }
}

private class SummaryAdapter(private val edit: (Match) -> Unit, private val delete: (Match) -> Unit) :
    ListAdapter<Match, SummaryHolder>(object : DiffUtil.ItemCallback<Match>() {
        override fun areItemsTheSame(oldItem: Match, newItem: Match) = oldItem.primary.id == newItem.primary.id
        // Actions must always hold the exact snapshot that the session currently validates.
        override fun areContentsTheSame(oldItem: Match, newItem: Match) = oldItem === newItem
    }) {
    private var deleting = false

    init { setHasStableIds(true) }

    override fun getItemId(position: Int) = getItem(position).primary.id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SummaryHolder {
        val context = parent.context
        val card = MaterialCardView(context).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
            }
            radius = resources.getDimension(R.dimen.ui_unified_card_radius)
            cardElevation = context.dp(1).toFloat()
            strokeWidth = 0
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.pre26_card_surface))
        }
        return SummaryHolder(card, edit, delete)
    }

    override fun onBindViewHolder(holder: SummaryHolder, position: Int) = holder.bind(getItem(position), deleting)

    override fun onViewAttachedToWindow(holder: SummaryHolder) = holder.setActionsBlocked(deleting)

    fun setActionsBlocked(value: Boolean, list: RecyclerView) {
        if (deleting == value) return
        deleting = value
        // A range-wide change races with remove/insert and can cancel their animations.
        // Cached holders get the current state on attach, even if RecyclerView skips bind.
        for (i in 0 until list.childCount) {
            (list.getChildViewHolder(list.getChildAt(i)) as SummaryHolder).setActionsBlocked(value)
        }
    }
}

private fun Context.reviewIcon(id: Int) = ContextCompat.getDrawable(this, id)?.mutate()?.also {
    DrawableCompat.setTint(it, duplicateGroupInk(this))
}
