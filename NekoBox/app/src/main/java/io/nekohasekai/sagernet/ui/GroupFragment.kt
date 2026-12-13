package io.nekohasekai.sagernet.ui

import android.animation.ObjectAnimator
import android.content.Intent
import android.text.TextUtils
import android.util.TypedValue
import androidx.appcompat.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.view.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.databinding.LayoutGroupItemBinding
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Match
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Member
import io.nekohasekai.sagernet.group.GroupClipboardExport
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.GroupUpdater.UpdateState
import io.nekohasekai.sagernet.ipinfo.NodeShareExport
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import io.nekohasekai.sagernet.widget.FlMenu
import io.nekohasekai.sagernet.widget.FlMenuPopup
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.applyManagementListInsets
import io.nekohasekai.sagernet.widget.canAnimateContent
import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GroupFragment : ToolbarFragment(R.layout.layout_group),
    Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var groupListView: RecyclerView
    lateinit var layoutManager: LinearLayoutManager
    lateinit var groupAdapter: GroupAdapter
    private lateinit var undoManager: DurableUndoSnackbar
    private val pendingGroupDeletion = PendingCardDeletion(
        makeSnackbar = { count -> snackbar(resources.getQuantityString(R.plurals.removed, count, count)) },
        refresh = { if (view != null && ::groupAdapter.isInitialized) groupAdapter.refreshPendingDeletion() },
        commit = { ids ->
            val removed = DurableDeleteManager.removeStagedGroups(ids)
            if (view != null && ::groupAdapter.isInitialized) {
                // Prune committed rows before the coordinator stops masking them, even if a
                // listener's reload was skipped while dragging or saving the group order.
                groupAdapter.forgetRemovedGroups(removed)
                groupAdapter.reload()
            }
            removed
        },
        rejected = {
            if (isResumed && !isHidden && !activity.duplicateGroupSession.state.value.showResults) {
                snackbar(R.string.durable_delete_unavailable).show()
            }
        },
    )

    private var preparedGroupId = 0L
    private var preparedGroups: GroupSnapshot? = null
    private var jump: GroupJumpController? = null
    private var highlightCard: com.google.android.material.card.MaterialCardView? = null
    private var jumpPageEntered = false
    internal fun onJumpPageEntered() { jumpPageEntered = true; jump?.onReady() }
    private val clearHighlightTask = Runnable { clearJumpHighlight() }
    private var searchState: GroupNameOrder.Search = GroupNameOrder.Search.Closed
    private var searchRow: View? = null
    private var searchInput: SearchView? = null
    private var classifyButton: View? = null
    private var searchEmpty: TextView? = null
    private var classificationPreview: AlertDialog? = null
    private var classificationJob: Job? = null
    private lateinit var groupAnimator: GroupSearchAnimator
    private var normalListAnchor: ListAnchor? = null
    private var touchHelper: ItemTouchHelper? = null
    private var duplicateReview: DuplicateGroupReviewViews? = null
    internal val duplicateReviewToolbar get() = duplicateReview?.toolbar
    internal val isDuplicateReviewTransitionRunning get() = duplicateReview?.isTransitionRunning == true
    internal var duplicateDeleteConfirmation: AlertDialog? = null
        private set
    private var duplicateDetail: Match? = null

    private data class GroupSnapshot(val all: List<ProxyGroup>, val counts: Map<Long, Long>, val jumpTarget: Long = 0L) {
        fun normallyVisible(group: ProxyGroup): Boolean =
            all.size <= 1 || !group.ungrouped || group.id == jumpTarget || (counts[group.id] ?: 0L) > 0L
    }

    private sealed interface GroupRow {
        val id: Long
        data class Card(val group: ProxyGroup, val count: Long?) : GroupRow {
            override val id: Long get() = group.id
        }
        data class Heading(override val id: Long, val label: String, val count: Int) : GroupRow
    }

    private class HeadingHolder(val label: TextView) : RecyclerView.ViewHolder(label)
    private data class ListAnchor(val id: Long, val position: Int, val offset: Int)

    internal suspend fun prepareGroupJump(id: Long): Boolean {
        val groups = withContext(Dispatchers.IO) { loadGroups(id) }
        if (groups.all.none { it.id == id && groups.normallyVisible(it) }) return false
        preparedGroupId = id
        preparedGroups = groups
        return true
    }

    private fun loadGroups(targetId: Long = 0L): GroupSnapshot {
        val groups = SagerDatabase.groupDao.allGroups().sortedWith(compareBy({ it.userOrder }, { it.id }))
        // Read counts with the list, not in a holder coroutine on every search bind.
        val counts = groups.associate { it.id to SagerDatabase.proxyDao.countByGroup(it.id) }
        return GroupSnapshot(groups, counts, targetId)
    }

    private fun clearJumpHighlight() {
        if (::groupListView.isInitialized) groupListView.removeCallbacks(clearHighlightTask)
        highlightCard?.isPressed = false
        highlightCard = null
    }

    private fun highlightGroup(id: Long) {
        val holder = groupListView.findViewHolderForItemId(id) as? GroupHolder ?: return
        if (holder.itemId != id || holder.proxyGroup.id != id) return
        val card = holder.itemView as? com.google.android.material.card.MaterialCardView ?: return
        clearJumpHighlight()
        highlightCard = card
        card.drawableHotspotChanged(card.width / 2f, card.height / 2f)
        card.isPressed = true
        groupListView.postDelayed(clearHighlightTask, android.view.ViewConfiguration.getTapTimeout().toLong())
    }

    override fun onResume() {
        super.onResume()
        (searchRow as? ViewGroup)?.let { row ->
            if (row.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                // Window and IME focus can settle after onResume. Keep the input out of
                // automatic focus until the restored hierarchy reaches its first frame.
                row.doOnPreDraw {
                    if (searchRow === row) row.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
                }
            }
        }
        jump?.onReady()
        detailAdapter()?.refresh()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            pendingGroupDeletion.detach()
            if (::undoManager.isInitialized) undoManager.dismiss()
            dismissDuplicateConfirmation()
            duplicateReview?.finishMotion()
            detailAdapter()?.forEachAttachedCard { it.detach() }
        } else duplicateReview?.let {
            renderDuplicateReview(activity.duplicateGroupSession.state.value)
            detailAdapter()?.refresh()
        }
    }

    override fun onStop() {
        pendingGroupDeletion.detach()
        if (::undoManager.isInitialized) undoManager.dismiss()
        dismissDuplicateConfirmation()
        duplicateReview?.finishMotion()
        detailAdapter()?.forEachAttachedCard { it.detach() }
        super.onStop()
    }

    override fun onDestroyView() {
        dismissDuplicateConfirmation()
        duplicateReview?.close()
        duplicateReview = null
        duplicateDetail = null
        if (::groupAdapter.isInitialized) groupAdapter.commitMove()
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        searchInput?.animate()?.cancel()
        searchInput?.setOnQueryTextListener(null)
        searchInput = null
        searchRow = null
        classifyButton = null
        searchEmpty = null
        classificationJob?.cancel()
        classificationJob = null
        classificationPreview?.setOnDismissListener(null)
        classificationPreview?.dismiss()
        classificationPreview = null
        if (::groupAnimator.isInitialized) groupAnimator.endAnimations()
        jump?.close()
        jump = null
        pendingGroupDeletion.detach()
        if (::undoManager.isInitialized) undoManager.dismiss()
        if (::groupAdapter.isInitialized) GroupManager.removeListener(groupAdapter)
        if (::groupListView.isInitialized) groupListView.adapter = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity

        view.applyManagementListInsets(requireActivity().findViewById(R.id.vpn_control_bar))
        toolbar.setTitle(R.string.menu_group)
        toolbar.inflateMenu(R.menu.add_group_menu)
        toolbar.setOnMenuItemClickListener(this)
        toolbar.menu.findItem(R.id.action_duplicate_group_scan)?.let { item ->
            item.icon = item.icon?.mutate()?.also {
                androidx.core.graphics.drawable.DrawableCompat.setTint(it, duplicateGroupInk(requireContext()))
            }
        }
        val duplicateSession = activity.duplicateGroupSession

        groupListView = view.findViewById(R.id.group_list)
        layoutManager = FixedLinearLayoutManager(groupListView)
        groupListView.layoutManager = layoutManager
        groupAnimator = GroupSearchAnimator(groupListView::canAnimateContent, { searchState.isOpen }, { it is GroupHolder })
        groupListView.itemAnimator = groupAnimator
        groupAdapter = GroupAdapter()
        GroupManager.addListener(groupAdapter)
        groupListView.adapter = groupAdapter
        val adapter = groupAdapter
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                GroupUpdater.updateStates.collect {
                    adapter.refreshAttachedProgress()
                    detailAdapter()?.forEachAttachedCard { card -> card.bindProgress() }
                }
            }
        }
        setupSearch()
        undoManager = DurableUndoSnackbar(activity, viewLifecycleOwner)
        duplicateReview = DuplicateGroupReviewViews(groupListView, toolbar, duplicateSession, ::DuplicateDetailAdapter) {
            confirmDuplicateDelete(listOf(it), all = false)
        }.also { review ->
            review.toolbar.inflateMenu(R.menu.add_group_menu)
            for (id in listOf(R.id.action_search_groups, R.id.action_duplicate_group_scan,
                R.id.action_update_all, R.id.action_new_group)) {
                review.toolbar.menu.removeItem(id)
            }
            review.toolbar.menu.findItem(R.id.action_duplicate_group_delete_all)?.let { item ->
                item.icon = item.icon?.mutate()?.also {
                    androidx.core.graphics.drawable.DrawableCompat.setTint(it, duplicateGroupInk(requireContext()))
                }
            }
            review.toolbar.setOnMenuItemClickListener(this)
        }
        toolbar.menu.removeItem(R.id.action_duplicate_group_delete_all)
        renderDuplicateReview(duplicateSession.state.value)

        jump = GroupJumpController(groupListView, layoutManager, { groupAdapter.groupList.map { it.id } },
            { jumpPageEntered && isResumed && !isHidden && groupListView.isShown },
            ::highlightGroup, ::clearJumpHighlight)
        if (preparedGroupId > 0L) {
            jump?.prepare(preparedGroupId)
            jump?.start()
        }
        if (preparedGroups == null) {
            viewLifecycleOwner.lifecycleScope.launch { adapter.reload() }
        }
        preparedGroups = null
        preparedGroupId = 0L

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { duplicateSession.state.collect(::renderDuplicateReview) }
                launch {
                    duplicateSession.deleteEvents.collect { event ->
                        when (event) {
                            is DuplicateGroupSession.DeleteEvent.Removed -> undoManager.show(event.batch)
                            DuplicateGroupSession.DeleteEvent.Unavailable -> snackbar(R.string.durable_delete_unavailable).show()
                        }
                    }
                }
            }
        }

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
        ) {
            private val awaitingSwipe = mutableMapOf<RecyclerView.ViewHolder, Any>()
            private var draggingHolder: RecyclerView.ViewHolder? = null

            override fun interpolateOutOfBoundsScroll(
                recyclerView: RecyclerView, viewSize: Int, viewSizeOutOfBounds: Int,
                totalSize: Int, msSinceStartScroll: Long,
            ): Int = GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)

            override fun getSwipeDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val holder = viewHolder as? GroupHolder ?: return 0
                val proxyGroup = holder.proxyGroup
                if (activity.duplicateGroupSession.state.value.showResults || holder in awaitingSwipe || holder.isReturningFromSwipe ||
                    groupAdapter.savingOrder ||
                    proxyGroup.id in pendingGroupDeletion.hiddenIds) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val holder = viewHolder as? GroupHolder ?: return 0
                val proxyGroup = holder.proxyGroup
                if (activity.duplicateGroupSession.state.value.showResults || searchState.isOpen || groupAdapter.savingOrder ||
                    proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating || holder.isReturningFromSwipe ||
                    awaitingSwipe.isNotEmpty() || pendingGroupDeletion.hiddenIds.isNotEmpty()) {
                    return 0
                }
                return super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                if (viewHolder != null && actionState != ItemTouchHelper.ACTION_STATE_IDLE) {
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) draggingHolder = viewHolder
                    groupAnimator.takeForTouch(viewHolder)
                }
                super.onSelectedChanged(viewHolder, actionState)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val holder = viewHolder as? GroupHolder ?: return
                val id = holder.proxyGroup.id
                val adapter = groupAdapter
                val swipe = Any()
                awaitingSwipe[holder] = swipe

                fun restore(animate: Boolean) {
                    if (awaitingSwipe[holder] !== swipe || holder.proxyGroup.id != id) return
                    awaitingSwipe.remove(holder)
                    val card = holder.itemView
                    if (card.parent !== groupListView) return
                    val helper = touchHelper ?: return
                    val offset = card.translationX
                    // Release only this finished swipe; otherwise ItemTouchHelper continues
                    // drawing it offscreen. Start the return at that same signed offset.
                    helper.onChildViewDetachedFromWindow(card)
                    if (animate && adapter.groupAt(holder.bindingAdapterPosition)?.id == id) {
                        holder.returnFromSwipe(offset)
                    }
                }

                // Keep ItemTouchHelper's original full-width exit. The I/O preview starts
                // after that exit, without holding a partially visible card or rebinding it.
                viewLifecycleOwner.lifecycleScope.launch {
                    val allowed = try {
                        DurableDeleteManager.previewGroupDeletion(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                        false
                    }
                    if (!adapter.isAttached()) return@launch
                    if (activity.duplicateGroupSession.state.value.showResults) {
                        restore(animate = false)
                        return@launch
                    }
                    if (allowed) {
                        if (!pendingGroupDeletion.stage(id)) restore(animate = false)
                        if (isHidden || !isResumed) pendingGroupDeletion.detach()
                    } else {
                        restore(animate = true)
                        if (pendingGroupDeletion.count == 0) snackbar(R.string.durable_delete_unavailable).show()
                    }
                }
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                return groupAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                awaitingSwipe.remove(viewHolder)
                groupAnimator.releaseFromTouch(viewHolder)
                if (draggingHolder === viewHolder) {
                    draggingHolder = null
                    groupAdapter.commitMove()
                }
            }
        }).also { it.attachToRecyclerView(groupListView) }

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_search_groups -> expandSearch()
            R.id.action_duplicate_group_scan -> {
                searchInput?.clearFocus()
                ViewCompat.getWindowInsetsController(toolbar)?.hide(WindowInsetsCompat.Type.ime())
                jump?.cancel()
                groupListView.stopScroll()
                activity.duplicateGroupSession.open()
            }
            R.id.action_duplicate_group_delete_all -> {
                val ready = activity.duplicateGroupSession.state.value.result as? DuplicateGroupSession.Result.Ready
                ready?.let { confirmDuplicateDelete(it.matches, all = true) }
            }

            // Saving here refreshes this list; only the Configuration entry needs a result.
            R.id.action_new_group -> startActivity(Intent(requireContext(), GroupSettingsActivity::class.java))

            R.id.action_update_all -> {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                    .setMessage(R.string.update_all_subscription)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        runOnDefaultDispatcher {
                            SagerDatabase.groupDao.allGroups()
                                .filter { it.type == GroupType.SUBSCRIPTION }
                                .forEach {
                                    GroupUpdater.startUpdate(it, true)
                                }
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }

            else -> return false
        }
        return true
    }

    override fun onBackPressed(): Boolean {
        pendingGroupDeletion.detach()
        if (::undoManager.isInitialized) undoManager.dismiss()
        val session = activity.duplicateGroupSession
        val state = session.state.value
        if (state.showResults || session.pendingResultReturn) {
            if (state.showResults) {
                if (state.detail != null) session.closeDetail() else session.dismissResults()
            }
            return true
        }
        if (searchRow?.isVisible != true) return false
        collapseSearch()
        return true
    }

    private fun renderDuplicateReview(state: DuplicateGroupSession.State) {
        val review = duplicateReview ?: return
        duplicateDetail = state.detail
        review.render(state, searchState.isOpen, animate = !isHidden)
    }

    private fun dismissDuplicateConfirmation() {
        duplicateDeleteConfirmation?.dismiss()
        duplicateDeleteConfirmation = null
    }

    private fun confirmDuplicateDelete(expected: List<Match>, all: Boolean) {
        val session = activity.duplicateGroupSession
        val state = session.state.value
        val ready = state.result as? DuplicateGroupSession.Result.Ready ?: return
        if (isHidden || !state.showResults || state.detail != null || state.deleting ||
            duplicateDeleteConfirmation != null || expected.isEmpty() ||
            expected.any { match -> ready.matches.none { it === match } }) return
        val count = expected.sumOf { it.duplicates.size }
        val title = if (all) R.string.duplicate_group_delete_all else R.string.duplicate_group_delete
        val message = if (all) getString(R.string.duplicate_group_confirm_delete_all, count)
            else getString(R.string.duplicate_group_confirm_delete, count,
                expected.single().primary.name.duplicateGroupDisplayName())
        duplicateDeleteConfirmation = MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> session.delete(expected) }
            .showWithDialogBackdrop().also { dialog ->
                dialog.setOnDismissListener { duplicateDeleteConfirmation = null }
            }
    }

    private fun detailAdapter() = duplicateReview?.detailList?.adapter as? DuplicateDetailAdapter

    private inner class DuplicateDetailAdapter(private val match: Match) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val members = listOf<Member?>(match.primary, null) + match.duplicates
        private val positions = members.mapIndexedNotNull { index, member -> member?.id?.let { it to index } }.toMap()
        private val rows = mutableMapOf<Long, GroupRow.Card>()
        private val dirty = linkedSetOf<Long>()
        private var list: RecyclerView? = null
        private var load: Job? = null

        init { setHasStableIds(true) }

        override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
            list = recyclerView
            refresh()
        }

        override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
            list = null
            load?.cancel()
            load = null
            dirty.clear()
        }

        fun groupAt(position: Int): ProxyGroup? {
            val owner = list ?: return null
            val state = activity.duplicateGroupSession.state.value
            if (!owner.isShown || state.detail !== match || !state.showResults || state.deleting) return null
            val member = members.getOrNull(position) ?: return null
            return rows[member.id]?.group
        }

        fun forEachAttachedCard(action: (GroupHolder) -> Unit) {
            val owner = list ?: return
            for (child in owner.children) (owner.getChildViewHolder(child) as? GroupHolder)?.let(action)
        }

        fun refresh(id: Long? = null) {
            val owner = list ?: return
            if (id == null) dirty.addAll(positions.keys) else if (id in positions) dirty.add(id) else return
            if (load?.isActive == true) return
            load = viewLifecycleOwner.lifecycleScope.launch {
                while (dirty.isNotEmpty()) {
                    val ids = dirty.toList()
                    dirty.clear()
                    val latest = try {
                        withContext(Dispatchers.IO) {
                            ids.associateWith { groupId ->
                                SagerDatabase.groupDao.getById(groupId)?.let { group ->
                                    GroupRow.Card(group, SagerDatabase.proxyDao.countByGroup(groupId))
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Keep the last available cards without exposing DAO errors or subscription fields.
                        continue
                    }
                    if (list !== owner || owner.adapter !== this@DuplicateDetailAdapter) return@launch
                    latest.forEach { (groupId, row) ->
                        if (row == null) rows.remove(groupId) else rows[groupId] = row
                        // Publish even when metadata compares equal (subscription/visual fields may change).
                        notifyItemChanged(positions.getValue(groupId))
                    }
                }
            }
        }

        fun refreshProgress(id: Long) {
            if (id !in positions) return
            forEachAttachedCard { card -> if (card.itemId == id) card.bindProgress() }
        }

        override fun getItemCount() = members.size
        override fun getItemId(position: Int) = members[position]?.id ?: -2L
        override fun getItemViewType(position: Int) = if (members[position] == null) SEARCH_HEADING else GROUP_CARD

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == GROUP_CARD) {
                return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false), reviewOnly = true)
            }
            return HeadingHolder(duplicateGroupSeparator(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
            })
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val member = members[position] ?: return
            val card = holder as GroupHolder
            val row = rows[member.id]
            if (row == null) {
                card.bindUnavailableReview(member)
            } else {
                card.bind(row.group, row.count) { id -> activity.openDuplicateGroup(match, id) }
            }
        }

        override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
            (holder as? GroupHolder)?.bindProgress(animate = false)
        }

        override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
            (holder as? GroupHolder)?.detach()
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder as? GroupHolder)?.recycle()
        }
    }

    private fun setupSearch() {
        val appBar = toolbar.parent as ViewGroup
        val row = layoutInflater.inflate(R.layout.layout_group_search, appBar, false) as ViewGroup
        val input = row.findViewById<SearchView>(R.id.group_search_input)
        val ink = ContextCompat.getColor(requireContext(), R.color.surge_text_primary)
        input.maxWidth = Int.MAX_VALUE
        input.findViewById<TextView>(androidx.appcompat.R.id.search_src_text).apply {
            id = R.id.group_search_query
            isSaveEnabled = false // The Fragment restores the exact query/mode, once.
            setTextColor(ink)
            setHintTextColor(ink)
        }
        val plate = input.findViewById<LinearLayout>(androidx.appcompat.R.id.search_plate)
        plate.setBackgroundColor(Color.TRANSPARENT)
        val clear = input.findViewById<View>(androidx.appcompat.R.id.search_close_btn)
        clear.visibility = View.GONE
        clear.layoutParams = LinearLayout.LayoutParams(0, 0) // SearchView can set it VISIBLE again.
        classifyButton = layoutInflater.inflate(R.layout.layout_group_search_classify, plate, false).apply {
            val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            background = GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.ui_unified_input_radius)
                setColor(ContextCompat.getColor(context, R.color.pre26_inset_surface))
                setStroke(resources.getDimensionPixelSize(R.dimen.card_stroke_width),
                    if (night) Color.WHITE else Color.BLACK)
            }
            (this as TextView).setTextColor(ink)
            backgroundTintList = null
            setOnClickListener { showClassificationPreview() }
        }.also { plate.addView(it, plate.indexOfChild(clear)) }
        row.findViewById<ImageView>(R.id.group_search_close).apply {
            setColorFilter(ink)
            setOnClickListener { collapseSearch() }
        }
        appBar.addView(row)
        searchRow = row
        searchInput = input
        searchEmpty = requireView().findViewById<TextView>(R.id.group_search_empty).apply {
            setText(R.string.group_search_no_matches)
        }
        input.setQuery(searchState.query, false)
        input.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                val next = searchState.type(newText)
                if (next != searchState) {
                    val revealMatches = searchState.query.isBlank() && next.query.isNotBlank()
                    classificationJob?.cancel()
                    searchState = next
                    renderSearchResults(revealMatches)
                }
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                hideSearchKeyboard(input)
                return true
            }
        })
        // PhoneWindow restores focus by ID independently of saveEnabled. Don't reconnect
        // the new SearchAutoComplete to the outgoing window's IME during recreation.
        if (searchState.isOpen) {
            row.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            toolbar.isVisible = false
            row.isVisible = true
            // An empty, still-loading list is not a stable focus target during recreation.
            requireView().apply {
                isFocusableInTouchMode = true
                requestFocus()
            }
        }
        updateSearchAffordances()
    }

    private fun expandSearch() {
        val row = searchRow ?: return
        val input = searchInput ?: return
        if (searchState.isOpen || row.isVisible) return
        rememberListAnchor()
        jump?.cancel()
        groupAdapter.commitMove()
        searchState = GroupNameOrder.Search.ByName()
        toolbar.isVisible = false
        row.isVisible = true
        TopBarSearchMotion.enter(input)
        renderSearchResults()
        input.requestFocus()
        input.post {
            if (searchInput === input && searchState.isOpen && input.hasFocus()) {
                ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private fun collapseSearch() {
        val row = searchRow ?: return
        val input = searchInput ?: return
        if (!searchState.isOpen) return
        searchState = GroupNameOrder.Search.Closed
        classificationJob?.cancel()
        groupAdapter.clearSearchHeadings()
        hideSearchKeyboard(input)
        groupListView.stopScroll()
        groupAdapter.updateDisplayedGroups()
        TopBarSearchMotion.exit(input) {
            if (searchInput === input && !searchState.isOpen) {
                row.isVisible = false
                toolbar.isVisible = true
                input.setQuery("", false)
            }
        }
    }

    private fun hideSearchKeyboard(input: SearchView) {
        ViewCompat.getWindowInsetsController(input)?.hide(WindowInsetsCompat.Type.ime())
        input.clearFocus()
    }

    private fun renderSearchResults(revealMatches: Boolean = false) {
        groupListView.stopScroll()
        groupAdapter.updateDisplayedGroups(revealMatches)
    }

    private fun updateSearchAffordances() {
        classifyButton?.isEnabled = groupAdapter.hasSnapshot && !groupAdapter.savingOrder &&
            !groupAdapter.isSearching && classificationJob?.isActive != true && classificationPreview == null
        searchEmpty?.isVisible = searchState.isOpen && groupAdapter.hasSnapshot &&
            !groupAdapter.isSearching && groupAdapter.itemCount == 0
    }

    private fun showClassificationPreview() {
        val input = searchInput ?: return
        val adapter = groupAdapter
        if (!searchState.isOpen || !adapter.hasSnapshot || adapter.savingOrder || adapter.isSearching ||
            classificationJob?.isActive == true || classificationPreview != null) return
        val root = adapter.allGroups.map { it.id }
        val candidates = adapter.classificationCandidates().map { it.id to it.displayName() }
        val query = searchState.query
        classificationJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val (families, ordered) = withContext(Dispatchers.Default) {
                    val byName: (Pair<Long, String>) -> String = { it.second }
                    if (query.isBlank()) {
                        val automatic = GroupClassification.refineSections(GroupClassification.namedClusters(candidates, byName), byName)
                        automatic to GroupClassification.stableClusterOrder(candidates, automatic)
                    } else {
                        val context = currentCoroutineContext()
                        val sections = GroupClassification.refineSections(
                            GroupNameOrder.searchClusters(candidates, query, byName, context::ensureActive), byName)
                        sections to GroupNameOrder.stackMatches(candidates, sections)
                    }
                }
                if (searchInput === input && searchState.isOpen && searchState.query == query) {
                    presentClassificationPreview(input, root, candidates, families, ordered)
                }
            } finally {
                if (searchInput === input) {
                    classificationJob = null
                    updateSearchAffordances()
                }
            }
        }
        updateSearchAffordances()
    }

    private fun presentClassificationPreview(
        input: SearchView,
        root: List<Long>,
        candidates: List<Pair<Long, String>>,
        families: List<GroupNameOrder.Cluster<Pair<Long, String>>>,
        ordered: List<Pair<Long, String>>,
    ) {
        val adapter = groupAdapter
        val proposed = GroupNameOrder.replaceVisibleSlots(root, ordered.map { it.first })
        if (families.isEmpty()) {
            snackbar(if (searchState.query.isBlank()) R.string.group_search_no_classified_matches else R.string.group_search_no_matches)
                .show()
            return
        }
        val preview = GroupNameOrder.previewText(ordered, families, getString(R.string.group_search_unclassified)) { it.second }
        hideSearchKeyboard(input)
        classificationPreview = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.group_search_classify)
            .setMessage(preview)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                // The preview may have gone stale while a group was added, renamed or reordered.
                if (adapter.allGroups.map { it.id } == root &&
                    adapter.classificationCandidates().map { it.id to it.displayName() } == candidates) {
                    collapseSearch()
                    if (proposed != root) adapter.saveOrder(proposed) { saved ->
                        if (saved) snackbar(R.string.group_order).setAction(R.string.undo) {
                            adapter.saveOrder(root)
                        }.show()
                    }
                } else snackbar(R.string.group_search_save_error).show()
            }
            .create().also { dialog ->
                dialog.setOnDismissListener {
                    classificationPreview = null
                    updateSearchAffordances()
                }
                dialog.show()
            }
        updateSearchAffordances()
    }

    private fun rememberListAnchor() {
        val position = layoutManager.findFirstVisibleItemPosition()
        val first = layoutManager.findViewByPosition(position) ?: return
        val id = groupAdapter.groupAt(position)?.id ?: return
        // LinearLayoutManager's scroll offset is measured from the outer, margin-inclusive edge.
        val bounds = Rect()
        layoutManager.getDecoratedBoundsWithMargins(first, bounds)
        normalListAnchor = ListAnchor(id, position, bounds.top - groupListView.paddingTop)
    }

    private fun restoreListAnchor() {
        val anchor = normalListAnchor ?: return
        if (searchState.isOpen || !groupAdapter.hasSnapshot) return
        normalListAnchor = null
        val rows = groupAdapter.groupList
        if (rows.isNotEmpty()) {
            val position = rows.indexOfFirst { it.id == anchor.id }.takeIf { it >= 0 }
                ?: anchor.position.coerceIn(rows.indices)
            layoutManager.scrollToPositionWithOffset(position, anchor.offset)
        }
    }

    private var pendingYamlGroupId: Long? = null
    private val exportOriginalYaml = registerForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) { uri ->
        val id = pendingYamlGroupId
        pendingYamlGroupId = null
        if (uri != null && id != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val text = checkNotNull(SubscriptionConfigStore.read(id)?.content?.let(GroupConfigSource::storedYaml))
                    checkNotNull(requireContext().contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(text) }
                }
                if (isAdded) showGroupExportResult(true, 0)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (isAdded) showGroupExportResult(false, 0) }
        }
    }
    private var pendingExportGroupId: Long? = null
    private var pendingExportOrderToken: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingYamlGroupId = savedInstanceState?.getLong("groupExport.yamlId")?.takeIf { it > 0L }
        pendingExportGroupId = savedInstanceState?.getLong(EXPORT_GROUP_STATE)?.takeIf { it > 0L }
        pendingExportOrderToken = savedInstanceState?.getString(EXPORT_ORDER_STATE)
        savedInstanceState?.let { state ->
            if (state.getBoolean(SEARCH_OPEN_STATE)) {
                searchState = GroupNameOrder.Search.ByName(state.getString(SEARCH_QUERY_STATE).orEmpty())
            }
            val id = state.getLong(SEARCH_ANCHOR_ID)
            if (id > 0L) normalListAnchor = ListAnchor(id, state.getInt(SEARCH_ANCHOR_POSITION),
                state.getInt(SEARCH_ANCHOR_OFFSET))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingYamlGroupId?.let { outState.putLong("groupExport.yamlId", it) }
        pendingExportGroupId?.let { outState.putLong(EXPORT_GROUP_STATE, it) }
        pendingExportOrderToken?.let { outState.putString(EXPORT_ORDER_STATE, it) }
        outState.putBoolean(SEARCH_OPEN_STATE, searchState.isOpen)
        if (searchState.isOpen) {
            outState.putString(SEARCH_QUERY_STATE, searchState.query)
        }
        normalListAnchor?.let {
            outState.putLong(SEARCH_ANCHOR_ID, it.id)
            outState.putInt(SEARCH_ANCHOR_POSITION, it.position)
            outState.putInt(SEARCH_ANCHOR_OFFSET, it.offset)
        }
    }

    private companion object {
        const val GROUP_CARD = 0
        const val SEARCH_HEADING = 1
        val ProgressPayload = Any()
        const val EXPORT_GROUP_STATE = "groupExport.id"
        const val EXPORT_ORDER_STATE = "groupExport.order"
        const val SEARCH_OPEN_STATE = "groupSearch.open"
        const val SEARCH_QUERY_STATE = "groupSearch.query"
        const val SEARCH_ANCHOR_ID = "groupSearch.anchorId"
        const val SEARCH_ANCHOR_POSITION = "groupSearch.anchorPosition"
        const val SEARCH_ANCHOR_OFFSET = "groupSearch.anchorOffset"
    }

    /** Build a single resolver snapshot for a deliberate group export. */
    private suspend fun groupExport(groupId: Long, clipboardOnly: Boolean = false, frozenOrder: LongArray? = null): Pair<String?, Int> {
        val context = requireContext().applicationContext
        val hideFailed = DataStore.hideFailedNodeCards
        val customFilter = templateGroups.filters().enabled(groupId)
        NodeCardOrderStore.awaitPending()
        return withContext(Dispatchers.IO) {
            val group = SagerDatabase.groupDao.getById(groupId)
                ?: error("The selected group no longer exists")
            val blocked = if (customFilter) nodeFilterKeywords(context) else emptyList()
            val selection = GroupExportSelection(groupId, null, emptySet(), hideFailed, blocked)
            val dao = SagerDatabase.proxyDao
            if (clipboardOnly && !GroupClipboardExport.canEncode(dao.countByGroup(groupId))) return@withContext null to 0
            val rows = dao.getByGroup(groupId)
            // The group-card limit uses the full count; filters still control file contents.
            if (clipboardOnly && !GroupClipboardExport.canEncode(rows.size.toLong())) return@withContext null to 0
            val visible = rows.filter { node ->
                selection.includes(node.id, node.groupId, node.status, node::displayName)
            }
            val nodes = if (frozenOrder != null) {
                val byId = visible.associateBy { it.id }
                frozenOrder.asSequence().mapNotNull(byId::get).toList()
            } else orderedGroupExportRows(context, group, visible)
            val snapshot = NodeShareExport(group.effectiveNodeDnsList())
            val links = mutableListOf<String>()
            for (node in nodes) {
                currentCoroutineContext().ensureActive()
                snapshot.link(node).takeIf(String::isNotBlank)?.let(links::add)
            }
            val payload = if (clipboardOnly) GroupClipboardExport.payloadOrNull(nodes.size.toLong()) {
                links.joinToString("\n")
            } else links.joinToString("\n")
            payload to snapshot.unresolvedCount
        }
    }

    private val exportProfiles =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { data ->
            val groupId = pendingExportGroupId
            val orderToken = pendingExportOrderToken
            pendingExportGroupId = null
            pendingExportOrderToken = null
            if (data == null || groupId == null) {
                orderToken?.let { GroupExportOrderSnapshot.delete(requireContext().cacheDir, it) }
                return@registerForActivityResult
            }
            val resolver = requireContext().contentResolver
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val order = orderToken?.let {
                        try { GroupExportOrderSnapshot.read(requireContext().cacheDir, it) }
                        finally { GroupExportOrderSnapshot.delete(requireContext().cacheDir, it) }
                    } ?: return@launch
                    val (links, unresolved) = groupExport(groupId, frozenOrder = order)
                    withContext(Dispatchers.IO) {
                        checkNotNull(resolver.openOutputStream(data)).bufferedWriter().use { it.write(checkNotNull(links)) }
                    }
                    if (isAdded) showGroupExportResult(true, unresolved)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isAdded) showGroupExportResult(false, 0)
                }
            }
        }

    private fun openGroupExportDocument(groupId: Long, name: String) {
        if (pendingExportGroupId != null || view == null || isHidden || !isResumed) return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val orderToken = withContext(Dispatchers.IO) {
                    NodeCardOrderStore.awaitPending()
                    val group = checkNotNull(SagerDatabase.groupDao.getById(groupId))
                    val hidden = templateGroups.filters().enabled(groupId)
                    val blocked = if (hidden) nodeFilterKeywords(requireContext().applicationContext) else emptyList()
                    val rows = SagerDatabase.proxyDao.getByGroup(groupId).filter {
                        !(DataStore.hideFailedNodeCards && NodeNameSearch.isFailed(it.status)) &&
                            (blocked.isEmpty() || !NodeNameSearch.hidden(it.displayName(), blocked))
                    }
                    val ordered = orderedGroupExportRows(requireContext().applicationContext, group, rows)
                    GroupExportOrderSnapshot.write(requireContext().cacheDir, ordered.map { it.id })
                }
                if (view == null || isHidden || !isResumed) {
                    GroupExportOrderSnapshot.delete(requireContext().cacheDir, orderToken)
                    return@launch
                }
                pendingExportGroupId = groupId
                pendingExportOrderToken = orderToken
                exportProfiles.launch(groupExportFileName(name, "TXT"))
            } catch (_: android.content.ActivityNotFoundException) {
                pendingExportGroupId = null
                pendingExportOrderToken?.let { GroupExportOrderSnapshot.delete(requireContext().cacheDir, it) }
                pendingExportOrderToken = null
                snackbar(R.string.file_manager_missing).show()
            } catch (_: SecurityException) {
                pendingExportGroupId = null
                pendingExportOrderToken?.let { GroupExportOrderSnapshot.delete(requireContext().cacheDir, it) }
                pendingExportOrderToken = null
                snackbar(R.string.file_manager_missing).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pendingExportGroupId = null
                pendingExportOrderToken?.let { GroupExportOrderSnapshot.delete(requireContext().cacheDir, it) }
                pendingExportOrderToken = null
                snackbar(R.string.action_export_err).show()
            }
        }
    }

    /** Report partial export separately from a successful file or clipboard operation. */
    private fun showGroupExportResult(success: Boolean, unresolved: Int) {
        val message = when {
            !success -> R.string.action_export_err
            unresolved > 0 -> R.string.share_entry_ip_unavailable
            else -> R.string.action_export_msg
        }
        snackbar(getString(message)).show()
    }

    private fun clearGroup(groupId: Long) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val batch = GroupManager.clearGroupUndoable(groupId)
                if (batch != null) undoManager.show(batch)
                else snackbar(getString(R.string.durable_delete_unavailable)).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                snackbar(getString(R.string.durable_delete_unavailable)).show()
            } finally {
                groupAdapter.reload()
            }
        }
    }

    inner class GroupAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>(), GroupManager.Listener {

        private var snapshot = preparedGroups
        val allGroups: List<ProxyGroup> get() = snapshot?.all.orEmpty()
        val hasSnapshot: Boolean get() = snapshot != null
        private var rows = emptyList<GroupRow>()
        private val headingIds = mutableMapOf<String, Long>()
        private var nextHeadingId = -2L
        fun clearSearchHeadings() = headingIds.clear()
        val groupList: List<ProxyGroup> get() = rows.mapNotNull { (it as? GroupRow.Card)?.group }
        fun groupAt(position: Int): ProxyGroup? = (rows.getOrNull(position) as? GroupRow.Card)?.group
        fun classificationCandidates(): List<ProxyGroup> {
            val hidden = pendingGroupDeletion.hiddenIds
            return allGroups.filter { it.id !in hidden && snapshot?.normallyVisible(it) == true }
        }
        var savingOrder = false
            private set
        private var moving = false
        private var reloadRevision = 0L
        private var searchJob: Job? = null
        // Keep the last completed (unmasked) query projection so swipe/undo never waits for regex work.
        private var displayedSections: List<GroupNameOrder.Cluster<ProxyGroup>>? = null
        private var needsReveal = false
        val isSearching: Boolean get() = searchJob?.isActive == true

        init {
            setHasStableIds(true)
            stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
            rows = displayedRows()
        }

        suspend fun reload() {
            onMainDispatcher {
                if (view == null || groupListView.adapter !== this@GroupAdapter || moving || savingOrder) {
                    return@onMainDispatcher
                }
                val revision = ++reloadRevision
                try {
                    val groups = withContext(Dispatchers.IO) { loadGroups() }
                    if (isAttached() && revision == reloadRevision && !moving && !savingOrder) {
                        snapshot = groups
                        updateDisplayedGroups()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    if (isAttached() && revision == reloadRevision && !moving && !savingOrder) {
                        updateDisplayedGroups()
                        snackbar(R.string.group_search_load_error).show()
                    }
                }
            }
        }

        internal fun isAttached(): Boolean = view != null && groupListView.adapter === this

        internal fun forgetRemovedGroups(ids: Set<Long>) {
            if (ids.isEmpty()) return
            reloadRevision++
            snapshot = snapshot?.let { it.copy(all = it.all.filterNot { group -> group.id in ids }, counts = it.counts - ids) }
            displayedSections = withoutGroups(displayedSections, ids)
            // Do not let a stale search job reintroduce a committed row (or leave isSearching set).
            updateDisplayedGroups()
        }

        internal fun refreshPendingDeletion() {
            if (!isAttached() || moving) return
            val next = if (searchState.query.isBlank()) displayedRows()
                else displayedSections?.let(::displayedSearchRows) ?: displayedRows()
            applyRows(next, false)
        }

        private fun displayedRows(): List<GroupRow> {
            val current = snapshot ?: return emptyList()
            val hidden = pendingGroupDeletion.hiddenIds
            val visible = current.all.filter { it.id !in hidden && (searchState.isOpen || current.normallyVisible(it)) }
            return visible.map { GroupRow.Card(it, current.counts[it.id]) }
        }

        private fun displayedSearchRows(sections: List<GroupNameOrder.Cluster<ProxyGroup>>): List<GroupRow> {
            val visible = withoutGroups(sections, pendingGroupDeletion.hiddenIds).orEmpty()
            val counts = snapshot?.counts.orEmpty()
            return buildList {
                for (section in visible) {
                    if (visible.size > 1) {
                        val id = headingIds.getOrPut(section.label) { nextHeadingId-- }
                        add(GroupRow.Heading(id, section.label, section.members.size))
                    }
                    section.members.mapTo(this) { GroupRow.Card(it, counts[it.id]) }
                }
            }
        }

        private fun withoutGroups(sections: List<GroupNameOrder.Cluster<ProxyGroup>>?, ids: Set<Long>) =
            if (ids.isEmpty()) sections else sections?.mapNotNull { section ->
                val members = section.members.filterNot { it.id in ids }
                section.copy(members = members).takeIf { members.isNotEmpty() }
            }

        fun updateDisplayedGroups(revealMatches: Boolean = false) {
            if (moving) return
            searchJob?.cancel()
            searchJob = null
            val current = snapshot
            val query = searchState.query
            if (query.isBlank() || current == null) {
                displayedSections = null
                needsReveal = false
                applyRows(displayedRows(), false)
                return
            }
            needsReveal = needsReveal || revealMatches
            val reveal = needsReveal
            searchJob = viewLifecycleOwner.lifecycleScope.launch {
                val sections = withContext(Dispatchers.Default) {
                    val context = currentCoroutineContext()
                    GroupNameOrder.searchClusters(current.all, query, ProxyGroup::displayName, context::ensureActive)
                }
                if (!isAttached() || snapshot !== current || searchState.query != query) return@launch
                displayedSections = sections
                val next = displayedSearchRows(sections)
                searchJob = null
                needsReveal = false
                val keepTop = reveal || !groupListView.canScrollVertically(-1)
                val structureChanged = rows.map { it.id } != next.map { it.id }
                applyRows(next, reveal)
                if (keepTop && structureChanged && itemCount > 0) layoutManager.scrollToPositionWithOffset(0, 0)
            }
            updateSearchAffordances()
        }

        private fun applyRows(next: List<GroupRow>, revealMatches: Boolean) {
            val old = rows
            val reveal = revealMatches && groupListView.canAnimateContent()
            if (old != next || reveal) {
                val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = old.size
                    override fun getNewListSize() = next.size
                    override fun areItemsTheSame(oldPosition: Int, newPosition: Int) =
                        old[oldPosition].id == next[newPosition].id

                    override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                        val before = old[oldPosition]
                        val after = next[newPosition]
                        return before == after && !(reveal && after is GroupRow.Card)
                    }

                    override fun getChangePayload(oldPosition: Int, newPosition: Int): Any? =
                        if (reveal && old[oldPosition] == next[newPosition] && next[newPosition] is GroupRow.Card)
                            GroupSearchAnimator.RevealPayload else null
                })
                rows = next
                diff.dispatchUpdatesTo(this)
            }
            updateSearchAffordances()
            restoreListAnchor()
        }

        override fun getItemViewType(position: Int) = if (rows[position] is GroupRow.Card) GROUP_CARD else SEARCH_HEADING

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == GROUP_CARD) return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false))
            val label = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPaddingRelative(dp2px(16), dp2px(8), dp2px(16), dp2px(4))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(context, R.color.surge_text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                ViewCompat.setAccessibilityHeading(this, true)
            }
            return HeadingHolder(label)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            groupAnimator.resetIfUnowned(holder)
            if (holder.itemView === highlightCard) clearJumpHighlight()
            when (val row = rows[position]) {
                is GroupRow.Card -> (holder as GroupHolder).bind(row.group, row.count)
                is GroupRow.Heading -> (holder as HeadingHolder).label.text = "${row.label} (${row.count})"
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (holder is GroupHolder && payloads.isNotEmpty() &&
                payloads.all { it === GroupSearchAnimator.RevealPayload || it === ProgressPayload }) {
                groupAnimator.resetIfUnowned(holder)
                if (payloads.any { it === ProgressPayload }) holder.bindProgress()
                return // Visual reveal never rebinds text or restarts status loading.
            }
            super.onBindViewHolder(holder, position, payloads)
        }

        override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
            (holder as? GroupHolder)?.bindProgress(animate = false)
            super.onViewAttachedToWindow(holder)
        }

        override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
            (holder as? GroupHolder)?.detach()
            super.onViewDetachedFromWindow(holder)
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder as? GroupHolder)?.recycle()
            if (holder.itemView === highlightCard) clearJumpHighlight()
            groupAnimator.releaseFromTouch(holder)
            groupAnimator.resetIfUnowned(holder)
            super.onViewRecycled(holder)
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemId(position: Int): Long = rows[position].id

        fun move(from: Int, to: Int): Boolean {
            if (searchState.isOpen || savingOrder || from == to || from !in rows.indices || to !in rows.indices) {
                return false
            }
            moving = true
            rows = rows.toMutableList().apply { add(to, removeAt(from)) }
            notifyItemMoved(from, to)
            return true
        }

        fun commitMove() {
            if (!moving) return
            moving = false
            val ids = GroupNameOrder.replaceVisibleSlots(allGroups.map { it.id }, groupList.map { it.id })
            saveOrder(ids)
        }

        fun saveOrder(ids: List<Long>, complete: (Boolean) -> Unit = {}) {
            if (!isAttached() || savingOrder) return
            savingOrder = true
            updateSearchAffordances()
            reloadRevision++
            GroupOrderStore.submit(ids) { result ->
                if (isAttached()) {
                    savingOrder = false
                    result.groups?.let { groups -> snapshot = GroupSnapshot(groups, snapshot?.counts.orEmpty()) }
                    updateDisplayedGroups()
                    if (result.error != null) snackbar(R.string.group_search_save_error).show()
                    complete(result.error == null)
                    viewLifecycleOwner.lifecycleScope.launch { reload() }
                }
            }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            reload()
            if (group.type == GroupType.SUBSCRIPTION) {
                GroupUpdater.startUpdate(group, true)
            }
        }

        override suspend fun groupRestored(group: ProxyGroup) {
            onMainDispatcher { activity.duplicateGroupSession.groupRestored(group.id) }
            reload()
        }

        override suspend fun groupRemoved(groupId: Long) = groupMembershipChanged(groupId)

        override suspend fun groupUpdated(group: ProxyGroup) {
            onMainDispatcher {
                detailAdapter()?.refresh(group.id)
                if (!isAttached() || moving || savingOrder) return@onMainDispatcher
                reload()
                if (isAttached()) updateProgress(group.id)
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            onMainDispatcher {
                // Update callbacks can be per-node progress; avoid recounting on these callbacks.
                val updating = groupId in GroupUpdater.updating
                detailAdapter()?.let { detail ->
                    if (!updating) detail.refresh(groupId)
                    detail.refreshProgress(groupId)
                }
                if (!isAttached()) return@onMainDispatcher
                if (!updating) reload()
                if (isAttached()) updateProgress(groupId)
            }
        }

        override suspend fun groupMembershipChanged(groupId: Long) {
            onMainDispatcher { detailAdapter()?.refresh(groupId) }
            reload()
        }

        fun refreshAttachedProgress() {
            if (!isAttached()) return
            for (child in groupListView.children) {
                (groupListView.getChildViewHolder(child) as? GroupHolder)?.bindProgress()
            }
        }

        private fun updateProgress(groupId: Long) {
            val index = rows.indexOfFirst { it.id == groupId }
            if (index >= 0) notifyItemChanged(index, ProgressPayload)
        }
    }

    inner class GroupHolder(binding: LayoutGroupItemBinding, private val reviewOnly: Boolean = false) :
        RecyclerView.ViewHolder(binding.root) {

        lateinit var proxyGroup: ProxyGroup
        val groupName = binding.groupName
        val groupStatus = binding.groupStatus
        val groupTraffic = binding.groupTraffic
        val groupUser = binding.groupUser
        val groupJump = binding.groupJump
        val editButton = binding.edit
        val optionsButton = binding.options
        private val subscriptionAction = GroupSubscriptionAction(
            binding.groupSubscriptionAction, binding.groupSubscriptionUpdate, binding.groupSubscriptionCancel,
        )
        val subscriptionUpdateProgress = binding.subscriptionUpdateProgress
        internal var optionsPopup: FlMenuPopup? = null
            private set
        private var liveUpdateState: UpdateState? = null
        private var menuRevision = 0L

        init {
            binding.groupUpdate.isGone = true // Only the shared profile-move picker uses this button.
            binding.groupSubscriptionAction.setOnClickListener {
                val group = boundGroup() ?: return@setOnClickListener
                if (group.type != GroupType.SUBSCRIPTION) return@setOnClickListener
                val state = GroupUpdater.updateStates.value[group.id]
                when (subscriptionAction.takeClick()) {
                    GroupSubscriptionAction.Mode.UPDATE ->
                        if (state == null) GroupUpdater.startUpdate(group, true)
                    GroupSubscriptionAction.Mode.CANCEL ->
                        if (state == UpdateState.RUNNING) GroupUpdater.cancelUpdate(group.id)
                    else -> Unit
                }
                // Reserve/cancel changes the live updater state synchronously; don't wait for a list rebind.
                bindProgress()
            }
        }

        private fun boundGroup(): ProxyGroup? {
            if (!::proxyGroup.isInitialized) return null
            val current = when (val adapter = bindingAdapter) {
                is GroupAdapter -> adapter.groupAt(bindingAdapterPosition)
                is DuplicateDetailAdapter -> adapter.groupAt(bindingAdapterPosition)
                else -> null
            } ?: return null
            return current.takeIf { it.id == proxyGroup.id && itemId == it.id }
        }

        private fun dismissOptions() {
            menuRevision++
            optionsPopup?.cancelImmediately()
            optionsPopup = null
        }

        private var swipeReturn: ObjectAnimator? = null
        internal val isReturningFromSwipe: Boolean get() = swipeReturn != null
        internal var swipeReturnStarted: ((Float) -> Unit)? = null

        internal fun returnFromSwipe(offset: Float) {
            if (offset == 0f) return
            groupAnimator.takeForTouch(this)
            itemView.translationX = offset
            swipeReturn = ObjectAnimator.ofFloat(itemView, View.TRANSLATION_X, offset, 0f).apply {
                duration = groupAnimator.removeDuration
                doOnEnd {
                    swipeReturn = null
                    itemView.translationX = 0f
                    groupAnimator.releaseFromTouch(this@GroupHolder)
                }
            }
            swipeReturnStarted?.invoke(offset)
            swipeReturn?.start()
        }

        fun detach() {
            swipeReturn?.cancel()
            dismissOptions()
            subscriptionAction.finishMotion()
        }

        fun recycle() {
            detach()
            subscriptionAction.reset()
            liveUpdateState = null
        }

        private fun onGroupMenuItemClick(item: MenuItem, menuGroup: ProxyGroup): Boolean {

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                activity.snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            when (item.itemId) {
                R.id.action_universal_qr -> {
                    QRCodeDialog(
                        menuGroup.toUniversalLink(), menuGroup.displayName()
                    ).showAllowingStateLoss(parentFragmentManager)
                }

                R.id.action_universal_clipboard -> {
                    export(menuGroup.toUniversalLink())
                }

                R.id.action_export_clipboard -> {
                    val groupId = menuGroup.id
                    val name = menuGroup.displayName()
                    val origin = duplicateDetail.takeIf { reviewOnly }
                    viewLifecycleOwner.lifecycleScope.launch {
                        try {
                            val (links, unresolved) = groupExport(groupId, clipboardOnly = true)
                            if (view == null || isHidden || !isResumed) return@launch
                            val current = activity.duplicateGroupSession.state.value
                            if (reviewOnly && (origin == null || current.detail !== origin || !current.showResults)) return@launch
                            if (links?.isEmpty() == true) {
                                snackbar(R.string.group_export_yaml_empty).show()
                                return@launch
                            }
                            GroupClipboardExport.deliver(links, openFile = { openGroupExportDocument(groupId, name) }) { payload ->
                                showGroupExportResult(SagerNet.trySetPrimaryClip(payload), unresolved)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (isAdded) showGroupExportResult(false, 0)
                        }
                    }
                }

                R.id.action_export_file -> {
                    openGroupExportDocument(menuGroup.id, menuGroup.displayName())
                }

                R.id.action_quick_export_yaml -> {
                    if (pendingYamlGroupId != null) return false
                    pendingYamlGroupId = menuGroup.id
                    try { exportOriginalYaml.launch(groupExportFileName(menuGroup.displayName(), "yaml")) }
                    catch (_: RuntimeException) {
                        pendingYamlGroupId = null
                        showGroupExportResult(false, 0)
                    }
                }

                R.id.action_clear -> {
                    if (reviewOnly || !item.isEnabled) return false
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                        .setMessage(R.string.clear_profiles_message)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            clearGroup(menuGroup.id)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }

            return true
        }


        internal fun bindUnavailableReview(member: Member) {
            check(reviewOnly)
            recycle()
            groupName.text = member.name.duplicateGroupDisplayName()
            groupUser.text = ""
            groupTraffic.isInvisible = true
            groupStatus.setText(R.string.duplicate_group_unavailable)
            groupJump.isGone = true
            groupJump.setOnClickListener(null)
            editButton.isGone = true
            optionsButton.isGone = true
        }

        fun bind(group: ProxyGroup, count: Long?, reviewJump: ((Long) -> Unit)? = null) {
            val sameGroup = ::proxyGroup.isInitialized && proxyGroup.id == group.id && proxyGroup.type == group.type
            if (!sameGroup) recycle()
            proxyGroup = group

            val isSubscription = proxyGroup.type == GroupType.SUBSCRIPTION
            editButton.isGone = proxyGroup.ungrouped
            optionsButton.isGone = false
            val name = proxyGroup.displayName()
            groupName.text = if (reviewOnly) name.duplicateGroupDisplayName() else name
            groupJump.isGone = if (reviewOnly) reviewJump == null else proxyGroup.ungrouped
            if (!reviewOnly) itemView.setOnClickListener { }
            groupJump.setOnClickListener {
                val current = boundGroup() ?: return@setOnClickListener
                if (reviewJump != null) reviewJump(current.id) else activity.openConfigurationGroup(current.id)
            }
            bindActions()
            bindProgress(animate = sameGroup)

            val subscription = proxyGroup.subscription
            val details = subscription?.takeIf { isSubscription }?.let {
                SubscriptionCardDetails.from(it.subscriptionUserinfo, it.bytesUsed, it.bytesRemaining, it.expiryDate)
            }
            val usage = details?.let {
                val used = SubscriptionCardDetails.compactBytes(it.used, spaced = true)
                when {
                    it.total != null -> getString(R.string.subscription_card_quota, used,
                        SubscriptionCardDetails.compactBytes(it.total))
                    it.used > 0 -> getString(R.string.subscription_used, used)
                    else -> null
                }
            }
            val expiry = details?.expiry
            groupTraffic.text = if (usage != null && expiry != null) {
                getString(R.string.subscription_card_expiry, usage, expiry)
            } else usage ?: expiry.orEmpty()
            groupTraffic.isInvisible = groupTraffic.text.isEmpty()

            groupUser.text = subscription?.username ?: ""

            // Progress/state notifications never touch this persisted snapshot. Keep the same
            // count and date throughout a run, including for a freshly created empty subscription.
            val status = when {
                count == null -> if (sameGroup) groupStatus.text else ""
                isSubscription -> {
                    val updated = SubscriptionCardDetails.updated(subscription?.lastUpdated?.toLong())
                    when {
                        updated != "-" -> getString(R.string.group_status_proxies_subscription, count, updated)
                        count == 0L -> getString(R.string.group_status_empty_subscription)
                        else -> getString(R.string.group_status_proxies, count)
                    }
                }
                count == 0L -> getString(R.string.group_status_empty)
                else -> getString(R.string.group_status_proxies, count)
            }
            if (!TextUtils.equals(groupStatus.text, status)) groupStatus.text = status
        }

        private fun bindActions() {
            editButton.setOnClickListener {
                val current = boundGroup() ?: return@setOnClickListener
                if (current.id in GroupUpdater.updating) return@setOnClickListener
                startActivity(Intent(it.context, GroupSettingsActivity::class.java).apply {
                    putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, current.id)
                })
            }

            optionsButton.setOnClickListener {
                val current = boundGroup() ?: return@setOnClickListener
                val stateAtOpen = GroupUpdater.updateStates.value[current.id]
                dismissOptions()
                val revision = menuRevision
                val popup = PopupMenu(requireContext(), it)
                popup.menuInflater.inflate(R.menu.group_action_menu, popup.menu)
                if (reviewOnly) popup.menu.findItem(R.id.action_clear)?.isEnabled = false
                if (current.type != GroupType.SUBSCRIPTION) {
                    popup.menu.removeItem(R.id.action_share_subscription)
                }
                optionsPopup = FlMenu.show(it, popup.menu) { item ->
                    val latest = boundGroup()
                    view != null && isAdded && revision == menuRevision &&
                        latest != null && latest.id == current.id && latest.type == current.type &&
                        GroupUpdater.updateStates.value[latest.id] == stateAtOpen &&
                        onGroupMenuItemClick(item, latest)
                } as FlMenuPopup
                val opened = optionsPopup
                viewLifecycleOwner.lifecycleScope.launch {
                    val eligible = withContext(Dispatchers.IO) {
                        SubscriptionConfigStore.read(current.id)?.content?.let(GroupConfigSource::storedYaml) != null
                    }
                    if (eligible && optionsPopup === opened && revision == menuRevision && boundGroup()?.id == current.id) {
                        opened?.setItemVisible(R.id.action_quick_export_yaml, true)
                    }
                }
            }
        }

        fun bindProgress(animate: Boolean = true) {
            if (!::proxyGroup.isInitialized || (reviewOnly && optionsButton.isGone)) return
            val id = proxyGroup.id
            val state = GroupUpdater.updateStates.value[id].takeIf { proxyGroup.type == GroupType.SUBSCRIPTION }
            val locked = state != null || id in GroupUpdater.updating
            if (state != liveUpdateState) {
                liveUpdateState = state
                dismissOptions()
            }
            val mode = if (proxyGroup.type != GroupType.SUBSCRIPTION) null else when (state) {
                UpdateState.RUNNING -> GroupSubscriptionAction.Mode.CANCEL
                UpdateState.CANCELLING -> GroupSubscriptionAction.Mode.CANCEL_DISABLED
                UpdateState.FINISHING -> GroupSubscriptionAction.Mode.UPDATE_DISABLED
                null -> if (locked) GroupSubscriptionAction.Mode.UPDATE_DISABLED else GroupSubscriptionAction.Mode.UPDATE
            }
            subscriptionAction.bind(mode, animate)
            val progress = GroupUpdater.progress[id].takeIf { state != null }
            subscriptionUpdateProgress.isVisible = state != null
            if (state != null) {
                subscriptionUpdateProgress.isIndeterminate = progress == null
                if (progress != null) {
                    subscriptionUpdateProgress.max = progress.max
                    subscriptionUpdateProgress.progress = progress.progress
                }
            }
            editButton.isEnabled = !locked
            editButton.alpha = if (locked) 0.5f else 1f
        }
    }
}
