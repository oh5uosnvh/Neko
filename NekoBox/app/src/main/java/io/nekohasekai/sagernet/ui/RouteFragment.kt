package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.PopupWindow
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DurableDeleteManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutEmptyRouteBinding
import io.nekohasekai.sagernet.databinding.LayoutRouteItemBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.NoTooltipToolbar
import io.nekohasekai.sagernet.widget.applyManagementListInsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var ruleListView: RecyclerView
    lateinit var ruleAdapter: RuleAdapter
    private val routeWrites = Mutex()
    private val pendingRuleDeletion = PendingCardDeletion(
        makeSnackbar = { count -> snackbar(resources.getQuantityString(R.plurals.removed, count, count)) },
        refresh = { if (hasRuleView()) ruleAdapter.refreshPendingRules() },
        commit = { ids ->
            routeWrites.withLock {
                val removed = DurableDeleteManager.removeStagedRules(ids)
                if (hasRuleView()) ruleAdapter.forgetArchivedRules(removed)
                removed
            }
        },
        rejected = { if (hasRuleView()) snackbar(R.string.durable_delete_unavailable).show() },
    )
    private var ruleTouchHelper: ItemTouchHelper? = null

    private fun hasRuleView(): Boolean = view != null && ::ruleAdapter.isInitialized &&
        ruleListView.adapter === ruleAdapter

    private fun notifyRouteChange() {
        // A reload hint must not replace the still-actionable Undo snackbar.
        if (pendingRuleDeletion.count == 0) needReload()
    }

    private var outboundPopup: PopupWindow? = null
    private var pendingProfileRuleId = 0L
    private val savingOutbounds = hashSetOf<Long>()

    override fun onResume() {
        super.onResume()
        if (::ruleAdapter.isInitialized && view != null) viewLifecycleOwner.lifecycleScope.launch { ruleAdapter.reload() }
    }

    private val chooseRuleProfile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val ruleId = pendingProfileRuleId
        pendingProfileRuleId = 0L
        if (result.resultCode == Activity.RESULT_OK && ruleId > 0) {
            val profileId = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
            if (profileId > 0) saveQuickOutbound(ruleId, profileId)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingProfileRuleId = savedInstanceState?.getLong("pendingProfileRuleId", 0L) ?: 0L
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("pendingProfileRuleId", pendingProfileRuleId)
    }

    private fun showQuickOutbound(anchor: View, ruleId: Long, outbound: Long) {
        if (ruleId in savingOutbounds || pendingProfileRuleId != 0L) return
        outboundPopup?.dismiss()
        outboundPopup = RouteOutboundMenu.show(anchor, outbound) { position ->
            when(position) {
                0 -> saveQuickOutbound(ruleId, 0)
                1 -> saveQuickOutbound(ruleId, -1)
                2 -> saveQuickOutbound(ruleId, -2)
                3 -> {
                    pendingProfileRuleId = ruleId
                    chooseRuleProfile.launch(Intent(requireContext(), ProfileSelectActivity::class.java).apply {
                        if (outbound > 0) ProfileManager.getProfile(outbound)?.let {
                            putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
                        }
                    })
                }
            }
        }
    }

    private fun saveQuickOutbound(ruleId: Long, outbound: Long) {
        if (!savingOutbounds.add(ruleId)) return
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { RouteOutboundStore.set(SagerDatabase.instance, ruleId, outbound) }
                if (saved == null) {
                    if (isAdded) snackbar(getString(R.string.route_quick_save_failed)).show()
                    return@launch
                }
                // UI labels are published from the latest persisted row so parallel switch updates win correctly.
                val latest = withContext(Dispatchers.IO) { SagerDatabase.rulesDao.getById(ruleId) } ?: return@launch
                ProfileManager.ruleIterator { onUpdated(latest) }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Logs.w(error)
                if (isAdded) snackbar(getString(R.string.route_quick_save_failed)).show()
            } finally { savingOutbounds.remove(ruleId) }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) pendingRuleDeletion.detach()
    }

    override fun onStop() {
        pendingRuleDeletion.detach()
        super.onStop()
    }

    override fun onDestroyView() {
        outboundPopup?.dismiss()
        outboundPopup = null
        if (::ruleAdapter.isInitialized) ProfileManager.removeListener(ruleAdapter)
        ruleTouchHelper?.attachToRecyclerView(null)
        ruleTouchHelper = null
        if (::ruleListView.isInitialized) ruleListView.adapter = null
        pendingRuleDeletion.detach()
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        activity = requireActivity() as MainActivity

        view.applyManagementListInsets(requireActivity().findViewById(R.id.vpn_control_bar))
        toolbar.setTitle(R.string.menu_route)
        toolbar.menu.clear()
        (toolbar as NoTooltipToolbar).useAnimatedOverflow()
        toolbar.inflateMenu(R.menu.add_route_menu)
        toolbar.setOnMenuItemClickListener(this)

        ruleListView = view.findViewById(R.id.route_list)
        ruleListView.layoutManager = FixedLinearLayoutManager(ruleListView)
        ruleAdapter = RuleAdapter()
        ProfileManager.addListener(ruleAdapter)
        ruleListView.adapter = ruleAdapter
        ruleTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START) {
            private var draggingHolder: RecyclerView.ViewHolder? = null

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) draggingHolder = viewHolder
                super.onSelectedChanged(viewHolder, actionState)
            }

            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.RuleHolder && ruleAdapter.isCurrentHolder(viewHolder)) {
                super.getSwipeDirs(recyclerView, viewHolder)
            } else {
                0
            }

            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (pendingRuleDeletion.hiddenIds.isEmpty() &&
                viewHolder is RuleAdapter.RuleHolder && ruleAdapter.isCurrentHolder(viewHolder)) {
                super.getDragDirs(recyclerView, viewHolder)
            } else {
                0
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                if (viewHolder is RuleAdapter.RuleHolder && ruleAdapter.containsVisibleRule(viewHolder.rule.id) &&
                    pendingRuleDeletion.stage(viewHolder.rule.id)) return
                // ItemTouchHelper retains a successfully swiped view until it is detached.
                // Recycle the rejected holder so it cannot leave an off-screen/blank row.
                if (viewHolder.itemView.parent === ruleListView) {
                    ruleTouchHelper?.onChildViewDetachedFromWindow(viewHolder.itemView)
                }
                if (viewHolder is RuleAdapter.RuleHolder) ruleAdapter.rebindRule(viewHolder.rule.id)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean = pendingRuleDeletion.hiddenIds.isEmpty() &&
                viewHolder is RuleAdapter.RuleHolder && ruleAdapter.isCurrentHolder(viewHolder) &&
                target is RuleAdapter.RuleHolder && ruleAdapter.isCurrentHolder(target) &&
                ruleAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                if (draggingHolder === viewHolder) {
                    draggingHolder = null
                    ruleAdapter.commitMove()
                }
            }

            // REQ-04：与配置页/分组页统一——拖到列表边缘匀速自动滚动（不随停留
            // 渐进加速），速度由偏好 dragScrollSpeed 驱动，替换默认的加速滚动。
            override fun interpolateOutOfBoundsScroll(
                recyclerView: RecyclerView,
                viewSize: Int,
                viewSizeOutOfBounds: Int,
                totalSize: Int,
                msSinceStartScroll: Long,
            ): Int {
                return GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)
            }
        }).also { it.attachToRecyclerView(ruleListView) }
    }

    override fun onDestroy() {
        if (::ruleAdapter.isInitialized) {
            ProfileManager.removeListener(ruleAdapter)
        }
        super.onDestroy()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_route -> {
                startActivity(Intent(context, RouteSettingsActivity::class.java))
            }
            R.id.action_reset_route -> {
                MaterialAlertDialogBuilder(activity).setTitle(R.string.route_reset_title)
                    .setMessage(R.string.route_reset_message)
                    .setPositiveButton(R.string.route_reset) { _, _ ->
                        if (!hasRuleView()) return@setPositiveButton
                        // Restore the staged projection before adding any missing standard rules.
                        pendingRuleDeletion.detach()
                        ruleAdapter.refreshPendingRules()
                        val adapter = ruleAdapter
                        viewLifecycleOwner.lifecycleScope.launch {
                            routeWrites.withLock {
                                withContext(Dispatchers.IO) { ProfileManager.ensureDefaultRoutes(reset = true) }
                            }
                            adapter.reload()
                            if (hasRuleView()) notifyRouteChange()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            R.id.action_manage_assets -> {
                startActivity(Intent(requireContext(), AssetsActivity::class.java))
            }
        }
        return true
    }

    inner class RuleAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>(), ProfileManager.RuleListener {

        private val allRules = ArrayList<RuleEntity>()
        private val ruleList = ArrayList<RuleEntity>()
        private val rowChanged = Any()
        private val rowRevision = AtomicLong()

        suspend fun reload() {
            val revision = rowRevision.get()
            val rules = withContext(Dispatchers.IO) { ProfileManager.getRules() }
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                // Field updates and successful deletes invalidate already-read snapshots.
                if (rowRevision.get() != revision) {
                    viewLifecycleOwner.lifecycleScope.launch { reload() }
                    return@post
                }
                allRules.clear()
                allRules.addAll(rules)
                val visible = visibleRules()
                // Keep holders for field-only changes.
                val sameRows = visible.size == ruleList.size && visible.indices.all { visible[it].id == ruleList[it].id }
                ruleList.clear()
                ruleList.addAll(visible)
                if (!sameRows) notifyDataSetChanged()
                else if (visible.isNotEmpty()) notifyItemRangeChanged(1, visible.size, rowChanged)
            }
        }

        private fun visibleRules(): List<RuleEntity> {
            val hidden = pendingRuleDeletion.hiddenIds
            return allRules.filter { it.id !in hidden }
        }

        fun containsVisibleRule(id: Long): Boolean = ruleList.any { it.id == id }

        fun rebindRule(id: Long) {
            val index = ruleList.indexOfFirst { it.id == id }
            if (index >= 0) notifyItemChanged(index + 1, rowChanged)
        }

        fun isCurrentHolder(holder: RuleHolder): Boolean =
            ruleList.getOrNull(holder.bindingAdapterPosition - 1)?.id == holder.rule.id &&
                holder.rule.id !in pendingRuleDeletion.hiddenIds

        fun forgetArchivedRules(ids: Set<Long>) {
            if (ids.isEmpty()) return
            rowRevision.incrementAndGet()
            allRules.removeAll { it.id in ids }
        }

        fun refreshPendingRules() {
            val visible = visibleRules()
            val ids = visible.mapTo(hashSetOf()) { it.id }
            // Only the projection changes. Remove the exact swiped row so ItemTouchHelper
            // clears its translation, and insert restored rows at their existing order slots.
            for (index in ruleList.indices.reversed()) {
                if (ruleList[index].id !in ids) {
                    ruleList.removeAt(index)
                    notifyItemRemoved(index + 1)
                }
            }
            for ((index, rule) in visible.withIndex()) {
                if (ruleList.getOrNull(index)?.id != rule.id) {
                    ruleList.add(index, rule)
                    notifyItemInserted(index + 1)
                }
            }
        }

        init {
            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): RecyclerView.ViewHolder {
            return if (viewType == 0) {
                DocumentHolder(LayoutEmptyRouteBinding.inflate(layoutInflater, parent, false))
            } else {
                RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))
            }
        }

        override fun getItemViewType(position: Int): Int {
            if (position == 0) return 0
            return 1
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is DocumentHolder) {
                holder.bind()
            } else if (holder is RuleHolder) {
                holder.bind(ruleList[position - 1])
            }
        }

        override fun getItemCount(): Int {
            return ruleList.size + 1
        }

        override fun getItemId(position: Int): Long {
            if (position == 0) return 0L
            return ruleList[position - 1].id
        }

        private val updated = HashSet<RuleEntity>()
        fun move(from: Int, to: Int): Boolean {
            if (from == to || from !in 1..ruleList.size || to !in 1..ruleList.size) return false
            rowRevision.incrementAndGet()
            val first = ruleList[from - 1]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from - 1 until to - 1) else Pair(-1, (from - 1) downTo to)
            for (i in range) {
                val next = ruleList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                ruleList[i] = next
                updated.add(next)
            }
            first.userOrder = previousOrder
            ruleList[to - 1] = first
            updated.add(first)
            // Drag is disabled while any row is staged, so both lists have the same order.
            allRules.clear()
            allRules.addAll(ruleList)
            notifyItemMoved(from, to)
            return true
        }

        fun commitMove() {
            val changes = updated.map { it.id to it.userOrder }
            updated.clear()
            if (changes.isEmpty()) return
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    SagerDatabase.instance.runInTransaction {
                        changes.forEach { (id, order) -> SagerDatabase.rulesDao.updateOrder(id, order) }
                    }
                }
                notifyRouteChange()
            }
        }

        override suspend fun onAdd(rule: RuleEntity) {
            rowRevision.incrementAndGet()
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                // A concurrent reload may already include this newly persisted row.
                if (allRules.none { it.id == rule.id }) {
                    allRules.add(rule)
                    refreshPendingRules()
                }
                notifyRouteChange()
            }
        }

        override suspend fun onUpdated(rule: RuleEntity) {
            rowRevision.incrementAndGet()
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                val fullIndex = allRules.indexOfFirst { it.id == rule.id }
                if (fullIndex < 0) return@post
                // Quick outbound changes must not undo an in-progress reorder or switch interaction.
                val updated = rule.copy(userOrder = allRules[fullIndex].userOrder)
                allRules[fullIndex] = updated
                val index = ruleList.indexOfFirst { it.id == rule.id }
                if (index >= 0 && ruleList[index] != updated) {
                    ruleList[index] = updated
                    // A non-null payload keeps this a same-holder update, not a card crossfade.
                    notifyItemChanged(index + 1, rowChanged)
                }
                notifyRouteChange()
            }
        }

        override suspend fun onRemoved(ruleId: Long) = onRestored()

        override suspend fun onRestored() {
            rowRevision.incrementAndGet()
            reload()
            onMainDispatcher { if (hasRuleView() && ruleAdapter === this@RuleAdapter) notifyRouteChange() }
        }

        override suspend fun onCleared() {
            rowRevision.incrementAndGet()
            ruleListView.post {
                if (view == null || ruleListView.adapter !== this) return@post
                allRules.clear()
                refreshPendingRules()
                notifyRouteChange()
            }
        }

        inner class DocumentHolder(binding: LayoutEmptyRouteBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind() {
                itemView.setOnClickListener {
                    it.context.launchCustomTab("https://matsuridayo.github.io/nb4a-route/")
                }
            }
        }

        private fun postFreshRule(ruleId: Long) {
            runOnDefaultDispatcher {
                val fresh = SagerDatabase.rulesDao.getById(ruleId) ?: return@runOnDefaultDispatcher
                ProfileManager.ruleIterator { onUpdated(fresh) }
            }
        }

        inner class RuleHolder(binding: LayoutRouteItemBinding) : RecyclerView.ViewHolder(binding.root) {

            lateinit var rule: RuleEntity
            val profileName = binding.profileName
            val profileType = binding.profileType
            internal val routeOutbound = binding.routeOutbound
            val editButton = binding.edit
            val shareLayout = binding.share
            val enableSwitch = binding.enable

            fun bind(ruleEntity: RuleEntity) {
                rule = ruleEntity
                val name = rule.displayName()
                if (profileName.text.toString() != name) profileName.text = name
                val summary = rule.mkSummary()
                if (profileType.text.toString() != summary) profileType.text = summary
                routeOutbound.text = rule.displayOutbound()
                routeOutbound.setTextColor(ContextCompat.getColor(itemView.context, RouteOutboundMenu.color(rule.outbound)))
                routeOutbound.isClickable = true
                routeOutbound.isFocusable = true
                routeOutbound.setOnClickListener { anchor ->
                    showQuickOutbound(anchor, rule.id, rule.outbound)
                }

                itemView.setOnClickListener(null)
                itemView.isClickable = false
                itemView.isFocusable = false
                enableSwitch.setOnCheckedChangeListener(null)
                enableSwitch.contentDescription = name
                enableSwitch.bind(rule.id) { enableSwitch.isChecked = rule.enabled }
                enableSwitch.setOnCheckedChangeListener { _, isChecked ->
                    val ruleId = rule.id
                    rule.enabled = isChecked
                    runOnDefaultDispatcher {
                        SagerDatabase.rulesDao.updateEnabled(ruleId, isChecked)
                        postFreshRule(ruleId)
                        onMainDispatcher {
                            if (hasRuleView()) notifyRouteChange()
                        }
                    }
                }
                editButton.setOnClickListener {
                    startActivity(Intent(it.context, RouteSettingsActivity::class.java).apply {
                        putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, rule.id)
                    })
                }
            }
        }

    }

}
