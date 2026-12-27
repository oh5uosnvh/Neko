package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.widget.QuickLongPress
import android.view.MenuItem
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.net.toUri
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceDataStore
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.NodeAddressMotion
import io.nekohasekai.sagernet.widget.NodeCardAnimator
import io.nekohasekai.sagernet.widget.canAnimateContent
import io.nekohasekai.sagernet.widget.NodeCardDragCallback
import io.nekohasekai.sagernet.widget.NodeCardGridLayoutManager
import io.nekohasekai.sagernet.widget.GroupPillMotion
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import io.nekohasekai.sagernet.widget.FlMenu
import io.nekohasekai.sagernet.widget.FlMenuPopup
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.proto.LatencyBatch
import io.nekohasekai.sagernet.bg.proto.TcpLatencyTest
import io.nekohasekai.sagernet.utils.CrashReports
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DurableDeleteManager
import io.nekohasekai.sagernet.database.GroupCredentialStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.NodeDeletionTarget
import io.nekohasekai.sagernet.database.ProfileCleanupPreview
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.withLatencyWriter
import io.nekohasekai.sagernet.database.groupAfterRemoval
import io.nekohasekai.sagernet.template.BuiltInTemplates
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutProfileListBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.parseHttp
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import io.nekohasekai.sagernet.group.GroupNodeFilterScope
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.LocalNodeDocument
import io.nekohasekai.sagernet.group.NodeFileSelection
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.group.SubscriptionNames
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.ipinfo.IpQueryDialog
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import io.nekohasekai.sagernet.ktx.alert
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnLifecycleDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ktx.showAllowingStateLoss
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.ktx.startFilesForResult
import io.nekohasekai.sagernet.ktx.tryToShow
import io.nekohasekai.sagernet.ui.profile.ChainSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HttpSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HysteriaSettingsActivity
import io.nekohasekai.sagernet.ui.profile.MieruSettingsActivity
import io.nekohasekai.sagernet.ui.profile.NaiveSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SSHSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksRSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanGoSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TuicSettingsActivity
import io.nekohasekai.sagernet.ui.profile.JuicitySettingsActivity
import io.nekohasekai.sagernet.ui.profile.VMessSettingsActivity
import io.nekohasekai.sagernet.ui.profile.WireGuardSettingsActivity
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.EndpointTextView
import io.nekohasekai.sagernet.widget.ProfileNameTextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.proxy.anytls.AnyTLSSettingsActivity
import moe.matsuri.nb4a.proxy.config.ConfigSettingActivity
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSSettingsActivity
import moe.matsuri.nb4a.ui.ConnectionTestNotification
import java.net.SocketTimeoutException

class ConfigurationFragment @JvmOverloads constructor(
    val select: Boolean = false, val selectedItem: ProxyEntity? = null, val titleRes: Int = 0
) : ToolbarFragment(R.layout.layout_group_list),
    PopupMenu.OnMenuItemClickListener,
    Toolbar.OnMenuItemClickListener,
    SearchView.OnQueryTextListener,
    OnPreferenceDataStoreChangeListener {

    interface SelectCallback {
        fun returnProfile(profileId: Long)
    }

    lateinit var adapter: GroupPagerAdapter
    lateinit var tabLayout: GroupPillTabLayout
    lateinit var groupPager: ViewPager2

    private lateinit var nodeCardSelection: NodeCardSelection

    private fun currentNodeSelection(): NodeCardSelection {
        val service = DataStore.serviceState
        val running = if (service.started || service == BaseService.State.Stopping) DataStore.currentProfile else null
        return NodeCardSelection(DataStore.selectedProxy, running)
    }

    internal fun refreshNodeSelection() {
        if (view == null) return
        val next = currentNodeSelection()
        if (::nodeCardSelection.isInitialized && nodeCardSelection == next) return
        nodeCardSelection = next
        childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach {
            it.adapter?.refreshNodeSelection(nodeCardSelection)
        }
    }

    private var lastHideNodeAddress: Boolean? = null

    private val topBar = TopBarController(this)
    private var duplicateBrowse: DuplicateGroupSession.Browse? = null
    @Volatile private var duplicateBrowseScope: Any? = null
    internal val isBrowsingDuplicates get() = duplicateBrowse != null
    private var duplicateGroupIds = emptyList<Long>()
    private val searchAcrossGroups get() = isBrowsingDuplicates || searchScope.current == SearchScopeController.Scope.GLOBAL
    private var duplicateGroupPicker: FlMenuPopup? = null
    private var duplicatePickerLoad: Job? = null
    private var duplicateActionPopup: FlMenuPopup? = null
    private var duplicateCleanupDialog: androidx.appcompat.app.AlertDialog? = null
    private data class ReviewTarget(val scope: Any, val displayedGroupId: Long)
    private val searchScope = SearchScopeController()
    private var coldPageId: Long? = null
    private var groupPillMotion: GroupPillMotion? = null
    private val groupTabs = LinkedHashMap<Long, TabLayout.Tab>()
    private var pageTransition: GroupPageTransition? = null
    private val groupSelection = ConfigurationGroupSelection()
    private var groupSelectionPreDraw: OneShotPreDrawListener? = null
    private var restoringPager = false
    private var groupHeaderHeight = 0
    private var groupCapsuleBottom = 0
    private val tabLongPressBindings = java.util.WeakHashMap<View, QuickLongPress>()
    internal var tabGroupPopup: FlMenuPopup? = null
        private set
    private val groupActions = ConfigurationGroupActions(this)
    private var searchQueryText = ""
    private var searchResultsAdapter: GroupFragment.ConfigurationAdapter? = null
    private val pendingNodeDeletion = PendingNodeDeletion<NodeDeletionTarget>()
    private var nodeUndo: Snackbar? = null
    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            settleNodeUndo()
            groupActions.close()
            topBar.collapseSearch()
        }
    }
    fun onSearchStateChanged(expanded: Boolean) {
        if (expanded) resultAnchor = null
        searchBackCallback.isEnabled = expanded && !isBrowsingDuplicates
        getCurrentGroupFragment()?.adapter?.refreshResultGestures()
    }
    // Observe the host activity, not tab/navigation hides: backgrounding alone minimizes tests.
    private val hostLifecycleObserver = object : androidx.lifecycle.DefaultLifecycleObserver {
        override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { minimizeActiveLatencyTest() }
        override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { resumeActiveLatencyTest() }
    }

    val alwaysShowAddress: Boolean get() = DataStore.alwaysShowAddress

    fun getCurrentGroupFragment(): GroupFragment? {
        return try {
            adapter.groupList.getOrNull(groupPager.currentItem)?.id?.let(::groupFragment)
        } catch (e: Exception) {
            Logs.e(e)
            null
        }
    }

    private fun groupFragment(id: Long): GroupFragment? =
        (childFragmentManager.findFragmentByTag("f$id") as? GroupFragment) ?: adapter.groupFragments[id]

    private fun onGroupPageSettled(position: Int) {
        val id = adapter.groupList.getOrNull(position)?.id ?: return
        updatePageThumbVisibility()
        syncLatencyQueue()
        coldPageId = null
        adapter.selectedGroupIndex = position
        val browse = duplicateBrowse
        if (browse != null) {
            (activity as? MainActivity)?.onDuplicateGroupSettled(browse.match, id)?.let {
                if (browse.groupId != it.groupId) invalidateReviewActions(it)
                duplicateBrowse = it
            }
        } else if (!select && DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L) != id) {
            DataStore.selectedGroup = id
        }
        if (searchQueryText.isNotBlank()) onSearchQueryChanged(searchQueryText, reusePrepared = true)
        cancelSelectedCardJump()
    }

    override fun onQueryTextChange(query: String): Boolean {
        // collapseSearch already restored the group filter before clearing the SearchView text.
        if (query != searchQueryText) onSearchQueryChanged(query)
        return false
    }

    override fun onQueryTextSubmit(query: String): Boolean = false

    @SuppressLint("DetachAndAttachSameFragment")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        childFragmentManager.setFragmentResultListener(BatchSubscriptionLinksDialog.KEY, this) { _, result ->
            val links = result.getStringArrayList(BatchSubscriptionLinksDialog.LINKS).orEmpty()
            if (links.isNotEmpty()) launchBatchGroupSettings(links = links)
        }
        groupActions.restoreState(savedInstanceState)
        pendingNodeLink = savedInstanceState?.getString("node.link.export")
        savedInstanceState?.getLong(STATE_PENDING_GROUP)?.takeIf { it > 0L }?.let(groupSelection::request)
        requireActivity().lifecycle.addObserver(hostLifecycleObserver)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        groupActions.saveState(outState)
        pendingNodeLink?.let { outState.putString("node.link.export", it) }
        if (duplicateBrowse == null) groupSelection.pendingId?.let { outState.putLong(STATE_PENDING_GROUP, it) }
    }

    private fun attachNormalTopBar() {
        toolbar.menu.clear()
        toolbar.inflateMenu(R.menu.add_profile_menu)
        toolbar.setOnMenuItemClickListener(this)
        updateDisplayMenuItems()
        requireView().findViewById<View>(R.id.native_topbar_groups).setOnClickListener(topBar::showGroupPicker)
        topBar.attach(toolbar, object : TopBarController.Callbacks {
                override fun onOpenDrawer() {
                    (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(androidx.core.view.GravityCompat.START)
                }
                override fun onTitleClicked() = scrollFromTitle()
                override fun onTitleLongClicked() = scrollFromTitle(bottom = true)
                override fun onAddClicked(anchor: View) {
                    if (isBrowsingDuplicates) return
                    AppCompatPopupWindowHelper.show(toolbar.menu.findItem(R.id.action_add)?.subMenu,
                        anchor, { onMenuItemClick(it) })
                }
                override fun onMoreClicked(anchor: View) {
                    if (isBrowsingDuplicates) return
                    showConfigurationOverflow(anchor)
                }
        })
    }

    private fun attachDuplicateTopBar() {
        // Keep the standard row, search animation, and icon spacing; replace only the review actions.
        val root = requireView()
        root.findViewById<ImageView>(R.id.compact_navigation_anchor).apply {
            setImageResource(R.drawable.baseline_arrow_back_24)
            contentDescription = getString(R.string.duplicate_group_back)
            setOnClickListener { (activity as? MainActivity)?.returnToDuplicateResults() }
        }
        root.findViewById<View>(R.id.native_topbar_jump).apply {
            setOnTouchListener(null)
            setOnLongClickListener(null)
            setOnClickListener {
                val primary = duplicateBrowse?.match?.primary?.id ?: return@setOnClickListener
                val index = adapter.groupList.indexOfFirst { it.id == primary }
                if (index >= 0) requestGroupPage(index) else snackbar(R.string.duplicate_group_unavailable).show()
            }
        }
        root.findViewById<View>(R.id.native_topbar_groups).apply {
            setOnTouchListener(null) // The normal picker can persist a drag/reorder.
            setOnClickListener(::showDuplicateGroupPicker)
        }
        // Group selection stays local to review; only creating/importing configurations is disabled.
        root.findViewById<View>(R.id.native_topbar_add).apply {
            isEnabled = false
            isFocusable = false
            alpha = 0.38f
        }
        root.findViewById<View>(R.id.native_topbar_more).setOnClickListener(::showConfigurationOverflow)
        toolbar.menu.findItem(R.id.action_add)?.isEnabled = false
    }

    private fun captureReviewTarget(): ReviewTarget? {
        val scope = duplicateBrowseScope ?: return null
        val id = duplicateBrowse?.groupId ?: return null
        return ReviewTarget(scope, id).takeIf(::isCurrentReviewTarget)
    }

    private fun isCurrentReviewTarget(target: ReviewTarget): Boolean {
        val browse = duplicateBrowse ?: return false
        // The host clears the session before the outgoing page has finished fading out.
        val active = (activity as? MainActivity)?.duplicateGroupSession?.state?.value?.browse ?: return false
        return duplicateBrowseScope === target.scope && active.match === browse.match &&
            active.groupId == target.displayedGroupId && !isHidden && view?.isShown == true &&
            isDuplicateGroupSettled(target.displayedGroupId)
    }

    private fun showConfigurationOverflow(anchor: View) {
        val keepOpen = setOf(
            R.id.action_order_origin, R.id.action_order_by_name, R.id.action_order_by_delay,
            R.id.action_layout_single, R.id.action_layout_double,
            R.id.action_order_custom, R.id.action_node_filter, R.id.action_hide_failed_nodes,
        )
        if (!isBrowsingDuplicates) {
            prepareConfigurationMenu(toolbar.menu)
            AppCompatPopupWindowHelper.show(toolbar.menu.findItem(R.id.action_misc)?.subMenu, anchor,
                { onMenuItemClick(it) }, { reserveLatencyTestRequest(it) },
                ::cancelLatencyTestReservation, keepOpen = keepOpen)
            return
        }
        val target = captureReviewTarget() ?: return
        if (!anchor.isAttachedToWindow) return
        dismissReviewPopup()
        // A separate MenuBuilder cannot dispatch into old Toolbar/child item listeners
        // before FlMenu gets to the scope check (including for keep-open commands).
        val menu = PopupMenu(anchor.context, anchor).apply { inflate(R.menu.add_profile_menu) }.menu
        val submenu = menu.findItem(R.id.action_misc)?.subMenu ?: return
        val group = adapter.groupList.firstOrNull { it.id == target.displayedGroupId } ?: return
        ConfigurationOrderMenu.apply(submenu, groupFragment(group.id)?.menuOrder(group.order) ?: templateGroups.order(group.order))
        submenu.findItem(if (DataStore.profileLayoutMode == 1) R.id.action_layout_double else R.id.action_layout_single)?.isChecked = true
        submenu.findItem(R.id.action_always_show_address)?.isChecked = DataStore.alwaysShowAddress
        submenu.findItem(R.id.action_node_filter)?.isChecked = templateGroups.filters().enabled(group.id)
        submenu.findItem(R.id.action_hide_failed_nodes)?.isChecked = DataStore.hideFailedNodeCards
        LatencyTestMenuPolicy.apply(submenu, DataStore.runningTest || pendingLatencyRequest != null)
        duplicateActionPopup = FlMenuPopup(anchor, submenu,
            { item ->
                if (isCurrentReviewTarget(target)) handleConfigurationAction(item, target, submenu)
                else { cancelLatencyTestReservation(); false }
            },
            { item -> isCurrentReviewTarget(target) && reserveLatencyTestRequest(item, target) },
            ::cancelLatencyTestReservation,
            keepOpen = keepOpen,
        ).also { it.show() }
    }

    private fun dismissReviewPopup() {
        duplicateActionPopup?.cancelImmediately()
        duplicateActionPopup = null
    }

    internal fun invalidateReviewActions(next: DuplicateGroupSession.Browse?) {
        duplicateBrowseScope = next?.let { Any() }
        duplicatePickerLoad?.cancel()
        duplicatePickerLoad = null
        duplicateGroupPicker?.cancelImmediately()
        duplicateGroupPicker = null
        tabGroupPopup?.cancelImmediately()
        dismissReviewPopup()
        duplicateCleanupDialog?.dismiss()
        duplicateCleanupDialog = null
        cancelLatencyTestReservation()
        activeLatencyDialog?.cancel(showSummary = false)
        latencyOverlay?.release()
        latencyOverlay = null
        if (view != null && next != null) updateLatencyOverlay()
    }

    private fun showDuplicateGroupPicker(anchor: View) {
        if (!isBrowsingDuplicates || !anchor.isAttachedToWindow) return
        duplicateGroupPicker?.cancelImmediately()
        val groups = adapter.groupList.toList()
        if (groups.isEmpty()) return
        val target = captureReviewTarget() ?: return
        duplicatePickerLoad?.cancel()
        duplicatePickerLoad = viewLifecycleOwner.lifecycleScope.launch {
            val counts = withContext(Dispatchers.IO) {
                groups.map { it.id }.chunked(500).flatMap(SagerDatabase.proxyDao::countGroups)
                    .associate { it.groupId to it.total }
            }
            if (!anchor.isAttachedToWindow || !isCurrentReviewTarget(target)) return@launch
            val menu = PopupMenu(requireContext(), anchor).menu
            groups.forEachIndexed { position, group ->
                menu.add(0, position + 1, position, "${group.displayName()}\u00b7${counts[group.id] ?: 0L}").apply {
                    isCheckable = true
                    isChecked = group.id == target.displayedGroupId
                }
            }
            duplicateGroupPicker = FlMenu.showNavigation(anchor, menu) { item ->
                if (isCurrentReviewTarget(target)) {
                    val id = groups.getOrNull(item.itemId - 1)?.id
                    val position = adapter.groupList.indexOfFirst { it.id == id }
                    if (position >= 0) requestGroupPage(position)
                }
                true
            }
        }
    }

    internal fun renderDuplicateBrowse(browse: DuplicateGroupSession.Browse?) {
        if (select) return
        val previous = duplicateBrowse
        if (previous == null && browse == null) return
        val scopeChanged = previous?.match !== browse?.match
        if (scopeChanged || previous?.groupId != browse?.groupId) invalidateReviewActions(browse)
        if (view != null && scopeChanged) {
            cancelSelectedCardJump()
            topBar.collapseSearch()
            duplicateGroupPicker?.cancelImmediately()
            duplicateGroupPicker = null
            searchScope.detach()
            searchResultsAdapter = null
        }
        duplicateBrowse = browse
        if (scopeChanged) duplicateGroupIds = browse?.match?.let { match ->
            (listOf(match.primary.id) + match.duplicates.map { it.id }).distinct()
        }.orEmpty()
        val requested = browse?.groupId ?: previous?.previousGroupId ?: return
        if (requested > 0L) groupSelection.request(requested)
        if (view == null || !::adapter.isInitialized) return

        if (scopeChanged) {
            attachNormalTopBar()
            if (browse != null) attachDuplicateTopBar()
            updateLatencyOverlay()
            childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach { it.onDuplicateBrowseScopeChanged() }
            adapter.applyBrowseScope()
            adapter.reload()
        }
        selectGroupWhenReady(requested, persist = false, reloadIfMissing = !scopeChanged)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!select) {
            (activity as? MainActivity)?.duplicateGroupSession?.state?.value?.browse?.let { browse ->
                duplicateBrowse = browse
                duplicateBrowseScope = Any()
                duplicateGroupIds = (listOf(browse.match.primary.id) + browse.match.duplicates.map { it.id }).distinct()
                groupSelection.request(browse.groupId)
            }
            attachNormalTopBar()
            if (isBrowsingDuplicates) attachDuplicateTopBar()
        } else topBar.attachSelection(toolbar, titleRes)

        groupPager = view.findViewById(R.id.group_pager)
        groupPager.isUserInputEnabled = DataStore.swipeToSwitchGroup
        tabLayout = view.findViewById(R.id.group_tab)
        tabLayout.fillShortGroupRow = true
        tabLayout.observeSubscriptionUpdates(viewLifecycleOwner)
        groupPillMotion = GroupPillMotion(tabLayout)
        val capsule = view.findViewById<View>(R.id.group_tab_bar)
        fun updateGroupHeader() {
            val capsuleBottom = if (capsule.isGone) 0 else capsule.bottom
            val height = capsuleBottom
            if (groupHeaderHeight != height || groupCapsuleBottom != capsuleBottom) {
                groupHeaderHeight = height
                groupCapsuleBottom = capsuleBottom
                childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach {
                    it.applyGroupHeader(height, capsuleBottom)
                }
            }
        }
        updateLatencyOverlay()
        capsule.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGroupHeader() }
        tabLayout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!restoringPager && groupSelection.pendingId == null && !tabLayout.isViewportLocked &&
                pageTransition?.isActive != true && groupPager.scrollState == ViewPager2.SCROLL_STATE_IDLE
            ) tabLayout.scrollTo(tabLayout.selectionScrollX(groupPager.currentItem), 0)
        }
        adapter = GroupPagerAdapter()
        ProfileManager.addListener(adapter)
        GroupManager.addListener(adapter)
        groupPager.adapter = adapter
        // Keep both neighboring fragments resident; each warms its card rows in onViewCreated.
        groupPager.offscreenPageLimit = 1
        // GroupPageTransition alone owns the strip during clicks and real pager swipes.
        tabLayout.onGroupTap = { requestGroupPage(it) }
        resetPageTransition()
        view.post { applyPendingGroupSelection() }
        if (!select) {
            groupActions.bindUndo()
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, searchBackCallback)
        DataStore.profileCacheStore.registerChangeListener(this)
        DataStore.configurationStore.registerChangeListener(this)
        refreshNodeSelection()
        // Main.immediate can resume inline. Publish and wire the adapter first.
        adapter.reload()
    }

    private fun bindGroupTab(tab: TabLayout.Tab, group: ProxyGroup) {
        val id = group.id
        tabLongPressBindings.remove(tab.view)?.unbind()
        GroupTabPill.bindTab(tab, group.displayName(), limitGroupName = true)
        bindTabUpdate(tab, group)
        // Material installs its name tooltip while updating the tab. Clear it before
        // binding our action (on API <26 TooltipCompat also clears the long-click listener).
        androidx.appcompat.widget.TooltipCompat.setTooltipText(tab.view, null)
        tabLongPressBindings[tab.view] = QuickLongPress(tab.view) { anchor ->
            val current = adapter.groupList.firstOrNull { it.id == id }
            val review = captureReviewTarget()
            if (isAdded && viewLifecycleOwnerLiveData.value != null && tab.position >= 0 && current != null &&
                (!isBrowsingDuplicates || (review != null && id in duplicateGroupIds))) {
                showTabGroupMenu(anchor, current, review)
                true
            } else false
        }
        groupTabs[id] = tab
    }

    /** Update membership in place. A real reorder falls back to rebuilding the strip. */
    private fun syncGroupTabs(): Map<Long, TabLayout.Tab> {
        val onGroupTap = tabLayout.onGroupTap
        tabLayout.onGroupTap = null // Allow Material to repair metadata when removing the selected tab.
        return try {
            updateGroupTabViews()
        } finally {
            tabLayout.onGroupTap = onGroupTap
        }
    }

    private fun bindTabUpdate(tab: TabLayout.Tab, group: ProxyGroup) {
        (tab.customView as? GroupTabPill)?.bindSubscription(
            tabLayout, group.id.takeIf { group.type == GroupType.SUBSCRIPTION },
        )
    }

    private fun updateGroupTabViews(): Map<Long, TabLayout.Tab> {
        val ids = adapter.groupList.map { it.id }
        val wanted = ids.toHashSet()
        if (groupTabs.entries.sortedBy { it.value.position }.map { it.key }.filter { it in wanted } !=
            ids.filter { it in groupTabs }) {
            tabLongPressBindings.values.forEach { it.unbind() }
            tabLongPressBindings.clear()
            tabLayout.removeAllTabs()
            groupTabs.clear()
        } else {
            for (id in groupTabs.keys.filterNot { it in wanted }) {
                val tab = groupTabs.remove(id) ?: continue
                tabLongPressBindings.remove(tab.view)?.unbind()
                tabLayout.removeTab(tab)
            }
        }
        for ((index, group) in adapter.groupList.withIndex()) {
            val tab = groupTabs[group.id]
            if (tab == null) {
                val added = tabLayout.newTab()
                tabLayout.addTab(added, index, false)
                bindGroupTab(added, group)
            } else if (tab.text != group.displayName()) {
                bindGroupTab(tab, group)
            } else bindTabUpdate(tab, group)
        }
        return ids.associateWith { groupTabs.getValue(it) }
    }

    internal fun prepareConfigurationMenu(menu: Menu) {
        getCurrentGroupFragment()?.checkOrderMenu()
        LatencyTestMenuPolicy.apply(menu, DataStore.runningTest || pendingLatencyRequest != null)
        updateDisplayMenuItems()
    }

    internal fun refreshTemplateOrdering() {
        if (view == null) return
        updateDisplayMenuItems()
        if (::adapter.isInitialized) getCurrentGroupFragment()?.checkOrderMenu()
        childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach { it.refreshTemplateOrdering() }
    }

    private fun scrollFromTitle(bottom: Boolean = false) {
        val fragment = getCurrentGroupFragment() ?: return
        val nodes = fragment.adapter ?: return
        val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
        val manager = fragment.layoutManager
        val selectedIndex = nodes.configurationIdList.indexOf(selectedProxy)
        val selectedVisible = selectedIndex >= 0 && selectedIndex in
            manager.findFirstCompletelyVisibleItemPosition()..manager.findLastCompletelyVisibleItemPosition()
        val target = ConfigurationNavigation.cardDestination(
            nodes.configurationIdList, selectedProxy, selectedVisible, bottom,
        ) ?: return
        cancelSelectedCardJump()
        selectedCardScroller = SelectedProfileScroller(fragment.configurationListView).also {
            it.scrollTo(target) { nodes.configurationIdList.toList() }
        }
    }


    private var selectedCardScroller: SelectedProfileScroller? = null
    internal fun cancelSelectedCardJump() {
        selectedCardScroller?.close()
        selectedCardScroller = null
    }
    fun requestGroupPage(position: Int) {
        if (restoringPager || groupSelection.pendingId != null) return
        val id = adapter.groupList.getOrNull(position)?.id ?: return
        resultAnchor = null
        tabGroupPopup?.cancelImmediately()
        groupPillMotion?.finish()
        pageTransition?.request(id)
    }

    internal fun isDuplicateGroupSettled(id: Long): Boolean =
        isBrowsingDuplicates && !restoringPager && groupSelection.pendingId == null &&
            pageTransition?.isActive == false && groupPager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
            adapter.groupList.getOrNull(groupPager.currentItem)?.id == id && duplicateBrowse?.groupId == id

    internal fun selectGroupAfterNavigation(id: Long) {
        val transition = pageTransition
        if (view != null && transition != null && !restoringPager &&
            groupSelection.pendingId == null && adapter.containsItem(id)) {
            groupPillMotion?.finish()
            transition.requestAfterPageSlide(id)
        } else {
            selectGroupWhenReady(id)
        }
    }

    internal fun selectGroupWhenReady(id: Long, persist: Boolean = !isBrowsingDuplicates, reloadIfMissing: Boolean = true) {
        if (id <= 0L || (isBrowsingDuplicates && id !in duplicateGroupIds)) return
        groupPillMotion?.finish()
        // Record the request before writing the preference or letting a pager callback run.
        groupSelection.request(id)
        if (!select && persist && !isBrowsingDuplicates) DataStore.selectedGroup = id
        if (view != null) {
            resetPageTransition()
            if (reloadIfMissing && !adapter.containsItem(id)) adapter.reload()
            applyPendingGroupSelection()
        }
    }

    private fun applyPendingGroupSelection() {
        val root = view ?: return
        if (restoringPager || pageTransition == null) return
        val position = groupSelection.pendingPosition(adapter.groupList.map { it.id })
        if (position < 0) return
        adapter.selectedGroupIndex = position
        groupPager.setCurrentItem(position, false)
        groupSelectionPreDraw?.removeListener()
        groupSelectionPreDraw = null
        if (isHidden) return
        // Center using post-layout bounds, including newly inserted tabs.
        groupSelectionPreDraw = root.doOnPreDraw {
            groupSelectionPreDraw = null
            val current = groupSelection.pendingPosition(adapter.groupList.map { it.id })
            if (current < 0) return@doOnPreDraw
            if (groupPager.currentItem != current || groupPager.isLayoutRequested ||
                tabLayout.isLayoutRequested || groupPager.scrollState != ViewPager2.SCROLL_STATE_IDLE
            ) {
                applyPendingGroupSelection()
                return@doOnPreDraw
            }
            val tab = tabLayout.getTabAt(current) ?: return@doOnPreDraw
            if (!tab.isSelected) tabLayout.selectTab(tab, false)
            for (index in 0 until tabLayout.tabCount) tabLayout.getTabAt(index)?.view?.isSelected = index == current
            tabLayout.scrollTo(tabLayout.selectionScrollX(current), 0)
            tabLayout.settleSelection(current)
            val id = adapter.groupList[current].id
            if (groupSelection.complete(id)) onGroupPageSettled(current)
        }
        root.postInvalidateOnAnimation()
    }

    private fun suppressPageThumb(groupId: Long): Boolean =
        pageTransition?.isActive == true || groupPager.scrollState != ViewPager2.SCROLL_STATE_IDLE ||
            adapter.groupList.getOrNull(groupPager.currentItem)?.id != groupId

    private fun updatePageThumbVisibility() {
        for (page in childFragmentManager.fragments.filterIsInstance<GroupFragment>()) {
            val id = page.arguments?.getLong(GroupFragment.ARG_GROUP_ID) ?: continue
            page.view?.findViewById<ConfigurationNodeList>(R.id.configuration_list)
                ?.setPageThumbSuppressed(suppressPageThumb(id))
        }
    }

    private fun resetPageTransition() {
        resultAnchor = null
        pageTransition?.let { groupPager.unregisterOnPageChangeCallback(it); it.close() }
        coldPageId = null
        pageTransition = GroupPageTransition(groupPager, tabLayout,
            ids = { adapter.groupList.map { it.id } },
            ignoreAutomaticCallbacks = {
                isHidden || restoringPager || groupSelection.pendingId != null || tabLayout.isViewportLocked
            },
            onDragStarted = { resultAnchor = null; groupPillMotion?.finish() },
            preparePage = { id, distant ->
                val incoming = groupFragment(id)?.adapter
                val cold = distant && incoming == null
                coldPageId = id.takeIf { cold }
                incoming?.ensureLoaded(searchQueryText, searchAcrossGroups)
                if (searchQueryText.isNotBlank()) searchScope.updateDeleteVisibility(false)
            },
            onPageJumped = { id ->
                groupFragment(id)?.let { page ->
                    page.adapter?.ensureLoaded(searchQueryText, searchAcrossGroups)
                    if (page.adapter != null && resultAnchor != null) positionSearchResult(page)
                }
            },
            isPageReady = { id ->
                groupFragment(id)?.let { page ->
                    page.adapter != null && positionSearchResult(page) && page.adapter?.isPageReady(
                        searchQueryText, searchAcrossGroups, advanceColdTailIfBlocked = coldPageId == id,
                    ) == true
                } == true
            },
            pageStatus = { id ->
                groupFragment(id)?.adapter?.drawGateStatus(searchQueryText, searchAcrossGroups)
                    ?: "group adapter not attached"
            },
            releaseColdTail = { id ->
                // Cancelled visits also release their staged rows, independently of selection.
                if (coldPageId == id) coldPageId = null
                groupFragment(id)?.adapter?.releaseColdTail()
            },
            onThumbVisibilityChanged = ::updatePageThumbVisibility,
            onSettled = { position ->
                if (!restoringPager && groupSelection.acceptsPagerCallback(position, groupPager.currentItem)) {
                    onGroupPageSettled(position)
                }
            },
        ).also { groupPager.registerOnPageChangeCallback(it) }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnMainDispatcher {
            if (store === DataStore.configurationStore && key == Key.SWIPE_TO_SWITCH_GROUP && view != null) {
                groupPager.isUserInputEnabled = DataStore.swipeToSwitchGroup
            }
            if (store === DataStore.configurationStore && templateGroups.affects(key)) refreshTemplateOrdering()
            if (key == Key.ALWAYS_SHOW_ADDRESS) {
                if (view != null) refreshCardDisplay()
            }
            if (store === DataStore.configurationStore && (key == Key.PROFILE_ID || key == Key.PROFILE_CURRENT)) {
                refreshNodeSelection()
            }
            // editingGroup
            if (store === DataStore.profileCacheStore && key == Key.PROFILE_GROUP) {
                if (view == null || duplicateBrowse != null || groupSelection.pendingId != null) return@runOnMainDispatcher
                val targetId = DataStore.editingGroup
                if (targetId > 0 && targetId != DataStore.selectedGroup) {
                    groupPillMotion?.finish()
                    resetPageTransition()
                    DataStore.selectedGroup = targetId
                    val targetIndex = adapter.groupList.indexOfFirst { it.id == targetId }
                    if (targetIndex >= 0) {
                        groupPager.setCurrentItem(targetIndex, false)
                    } else {
                        adapter.reload()
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        cancelSelectedCardJump()
        invalidateReviewActions(null)
        activeLatencyDialog = null
        cardLatencyResults = null
        cardLatencyRenderQueue.clear()
        cardLatencyRenderQueue.setPaused(false)
        latencyCardsPaused = false
        latencyMenuTransitionRunning = false
        attachedLatencyCards.clear()
        duplicateGroupPicker?.cancelImmediately()
        duplicateGroupPicker = null
        duplicateBrowse = null
        duplicateGroupIds = emptyList()
        topBar.detach()
        searchScope.detach()
        searchBackCallback.isEnabled = false
        searchQueryText = ""
        searchResultsAdapter = null
        groupSelectionPreDraw?.removeListener()
        groupSelectionPreDraw = null
        groupPillMotion?.finish()
        groupPillMotion = null
        groupTabs.clear()
        coldPageId = null
        if (::groupPager.isInitialized) pageTransition?.let { groupPager.unregisterOnPageChangeCallback(it); it.close() }
        pageTransition = null
        groupHeaderHeight = 0
        groupCapsuleBottom = 0
        if (::tabLayout.isInitialized) tabLayout.onGroupTap = null
        tabLongPressBindings.values.forEach { it.unbind() }
        tabLongPressBindings.clear()
        settleNodeUndo(refreshView = false)
        groupActions.close()
        DataStore.profileCacheStore.unregisterChangeListener(this)
        DataStore.configurationStore.unregisterChangeListener(this)
        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }
        super.onDestroyView()
    }

    override fun onDestroy() {
        activity?.lifecycle?.removeObserver(hostLifecycleObserver)
        DataStore.profileCacheStore.unregisterChangeListener(this)
        DataStore.configurationStore.unregisterChangeListener(this)

        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }

        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshNodeSelection()
        val currentHidden = DataStore.hideNodeAddress
        if (lastHideNodeAddress != currentHidden && ::adapter.isInitialized) {
            lastHideNodeAddress = currentHidden
            adapter.groupFragments.values.forEach {
                it.refreshAddresses(animate = false, force = true)
                it.adapter?.notifyDataSetChanged()
            }
        }
        updateDisplayMenuItems()

        resumeActiveLatencyTest()
    }

    private fun updateDisplayMenuItems() {
        if (select || !isAdded) return
        toolbar.menu.findItem(R.id.action_always_show_address)?.isChecked = DataStore.alwaysShowAddress
        if (::adapter.isInitialized) adapter.groupList.getOrNull(groupPager.currentItem)?.let { group ->
            toolbar.menu.findItem(R.id.action_node_filter)?.isChecked = templateGroups.filters().enabled(group.id)
        }
    }

    private fun refreshCardDisplay() {
        updateDisplayMenuItems()
        if (::adapter.isInitialized) {
            val current = getCurrentGroupFragment()
            adapter.groupFragments.values.forEach { it.refreshAddresses(animate = it === current) }
        }
    }

    internal val globalSearchOpen: Boolean get() = !select && !isBrowsingDuplicates &&
        searchBackCallback.isEnabled && searchScope.current == SearchScopeController.Scope.GLOBAL

    private data class ResultAnchor(val group: Long, val profile: Long)
    private var resultAnchor: ResultAnchor? = null

    internal fun revealGlobalSearchResult(profile: ProxyEntity) {
        if (!globalSearchOpen || restoringPager || groupSelection.pendingId != null ||
            pageTransition?.isActive != false || !adapter.containsItem(profile.groupId)) return
        val rows = getCurrentGroupFragment()?.adapter ?: return
        if (!rows.hasCurrentSearchResult()) return
        tabGroupPopup?.cancelImmediately()
        groupPillMotion?.finish()
        cancelSelectedCardJump()
        val anchor = ResultAnchor(profile.groupId, profile.id)
        pageTransition?.requestReplacingContent(anchor.group) {
            // Only reset the filter after the outgoing search results have been captured.
            topBar.collapseSearch()
            resultAnchor = anchor
        }
    }

    // Position the actual result in the unfiltered destination under the transition cover.
    // Cold groups expose their ordered IDs in batches; never scroll using a search index.
    private fun positionSearchResult(page: GroupFragment): Boolean {
        val anchor = resultAnchor ?: return true
        if (page.proxyGroup.id != anchor.group) return true
        val rows = page.adapter ?: return false
        if (!rows.hasCurrentUnfilteredResult()) return false
        val index = rows.configurationIdList.indexOf(anchor.profile)
        if (index < 0 && rows.awaitingColdRows) {
            rows.releaseColdTail()
            return false
        }
        resultAnchor = null
        if (index >= 0 && index !in page.layoutManager.findFirstCompletelyVisibleItemPosition()..
            page.layoutManager.findLastCompletelyVisibleItemPosition()) {
            page.layoutManager.scrollToPositionWithOffset(index, 0)
            return false // Wait for layout and binding at the new anchor before uncovering.
        }
        return true
    }

    private fun onSearchQueryChanged(query: String, reusePrepared: Boolean = false) {
        searchQueryText = query
        val current = getCurrentGroupFragment()?.adapter
        if (searchResultsAdapter !== current) {
            searchResultsAdapter?.filter("", global = false)
            searchResultsAdapter = current
        }
        // Old rows are still on screen while the new query loads. They are not deletable results.
        searchScope.updateDeleteVisibility(false)
        val global = searchAcrossGroups
        if (reusePrepared) {
            current?.let {
                it.ensureLoaded(query, global)
                onSearchResultsChanged(it)
            }
        } else current?.filter(query, global)
        current?.refreshResultGestures()
    }

    private fun onSearchResultsChanged(source: GroupFragment.ConfigurationAdapter) {
        val page = getCurrentGroupFragment() ?: return
        if (page.adapter !== source) return
        source.refreshResultGestures()
        if (resultAnchor != null) positionSearchResult(page)
        searchScope.updateDeleteVisibility(
            !select && !isBrowsingDuplicates && searchQueryText.isNotBlank() && source.hasCurrentSearchResult() &&
                source.configurationIdList.isNotEmpty(),
        )
    }

    private fun deleteCurrentSearchResults() {
        if (isBrowsingDuplicates) return
        val query = topBar.searchField?.query?.toString().orEmpty()
        val page = getCurrentGroupFragment() ?: return
        val adapter = page.adapter ?: return
        if (query.isBlank() || !adapter.hasCurrentSearchResult()) return
        val scope = searchScope.current
        val ids = adapter.configurationIdList.toList()
        if (ids.isEmpty()) return
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            val names = withContext(Dispatchers.IO) {
                val first = ids.take(10)
                val rows = ProfileManager.getProfiles(first).associateBy { it.id }
                first.mapNotNull { id -> rows[id]?.let { AddressRedactor.beanTitle(it.requireBean(), DataStore.hideNodeAddress) } }
            }
            if (isBrowsingDuplicates || page.adapter !== adapter || !adapter.hasCurrentSearchResult() ||
                adapter.configurationIdList != ids) return@launch
            val message = resources.getQuantityString(R.plurals.configuration_cleanup_count, ids.size, ids.size) +
                "\n\n" + names.joinToString("\n") + if (ids.size > names.size) "\n…" else ""
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm).setMessage(message)
                .setPositiveButton(R.string.yes) { _, _ ->
                    if (isBrowsingDuplicates || getCurrentGroupFragment() !== page || page.adapter !== adapter ||
                        !adapter.hasCurrentSearchResult() ||
                        searchScope.current != scope || topBar.searchField?.query?.toString() != query ||
                        adapter.configurationIdList != ids) return@setPositiveButton
                    page.deleteNodes(ids, global = scope == SearchScopeController.Scope.GLOBAL)
                }.setNegativeButton(R.string.no, null).show()
        }
    }

    internal fun stageGroupClear(groupId: Long) {
        clearGroupNodes(groupId, null)
    }

    private fun clearGroupNodes(groupId: Long, review: ReviewTarget?) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val ids = withContext(Dispatchers.IO) { SagerDatabase.proxyDao.getIdsByGroup(groupId) }
                stageNodeDeletion(ids, groupId, review = review)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                snackbar(R.string.durable_delete_unavailable).show()
            }
        }
    }

    private suspend fun stageNodeDeletion(
        ids: Collection<Long>, groupId: Long?, cleanup: ProfileCleanupPreview? = null, review: ReviewTarget? = null,
    ) {
        fun valid() = if (review == null) !isBrowsingDuplicates else
            isCurrentReviewTarget(review) && groupId != null && groupId in duplicateGroupIds && adapter.containsItem(groupId)
        if (!valid()) return
        val targets = DurableDeleteManager.previewNodeDeletion(ids, groupId, cleanup?.duplicate)
        if (!valid()) return
        if (targets.isEmpty()) {
            if (pendingNodeDeletion.count == 0) {
                snackbar(if (cleanup == null) R.string.configuration_no_cleanup else R.string.configuration_cleanup_changed).show()
            }
            return
        }
        val fresh = targets.filterKeys { it !in pendingNodeDeletion.hiddenIds }
        if (fresh.isEmpty()) return
        settleNodeUndo()
        pendingNodeDeletion.stage(fresh)
        refreshStagedNodeDeletion()
        val count = pendingNodeDeletion.count
        val bar = snackbar(resources.getQuantityString(R.plurals.removed, count, count))
            .setDuration(Snackbar.LENGTH_LONG)
        bar.setAction(R.string.undo) {
            if (nodeUndo === bar) {
                nodeUndo = null
                pendingNodeDeletion.undo()
                refreshStagedNodeDeletion()
            }
        }.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                if (nodeUndo !== transientBottomBar) return
                nodeUndo = null
                commitNodeDeletion()
            }
        })
        // Material can deliver an old dismissal after the new Snackbar has started.
        nodeUndo = bar
        bar.show()
        if (isHidden || !isResumed) settleNodeUndo()
    }

    private fun refreshStagedNodeDeletion() {
        childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach { page ->
            page.refreshStagedNodeDeletion()
        }
    }

    private fun settleNodeUndo(refreshView: Boolean = true) {
        val previous = nodeUndo
        nodeUndo = null
        previous?.dismiss()
        commitNodeDeletion(refreshView)
    }

    private fun commitNodeDeletion(refreshView: Boolean = true) {
        val targets = pendingNodeDeletion.beginCommit()
        if (targets.isEmpty()) return
        val owner = viewLifecycleOwnerLiveData.value
        // Dismissal during view teardown must not cancel a commit the user already accepted.
        runOnMainDispatcher {
            val removed = try {
                DurableDeleteManager.commitNodeDeletion(targets)
            } catch (e: Exception) {
                Logs.w(e)
                emptySet()
            }
            val rejected = removed.size != targets.size
            pendingNodeDeletion.finishCommit(targets.keys)
            if (view != null && (refreshView || owner !== viewLifecycleOwnerLiveData.value)) {
                refreshStagedNodeDeletion()
                if (rejected && nodeUndo == null) snackbar(R.string.configuration_cleanup_changed).show()
            }
        }
    }

    private fun confirmCleanup(groupId: Long, duplicate: Boolean, review: ReviewTarget? = null) {
        if (DataStore.runningTest || pendingLatencyRequest != null) return
        val owner = viewLifecycleOwner
        fun valid() = owner === viewLifecycleOwnerLiveData.value &&
            if (review == null) !isBrowsingDuplicates else isCurrentReviewTarget(review)
        owner.lifecycleScope.launch {
            try {
                val preview = if (duplicate) ProfileManager.previewDuplicateCleanup(groupId, DataStore.hideNodeAddress)
                    else ProfileManager.previewUnavailableCleanup(groupId)
                if (!valid()) return@launch
                if (preview.count == 0) {
                    snackbar(R.string.configuration_no_cleanup).show()
                    return@launch
                }
                val count = preview.count
                val message = buildString {
                    append(resources.getQuantityString(R.plurals.configuration_cleanup_count, count, count))
                    if (preview.names.isNotEmpty()) {
                        append("\n\n").append(preview.names.joinToString("\n"))
                        if (count > preview.names.size) append("\n…")
                    }
                }
                if (review != null) duplicateCleanupDialog?.dismiss()
                val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm).setMessage(message)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        if (!valid()) return@setPositiveButton
                        owner.lifecycleScope.launch {
                            val token = DataStore.acquireTestToken()
                            if (token == 0) return@launch
                            try {
                                stageNodeDeletion(preview.ids, groupId, preview, review)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Logs.w(e)
                                if (valid()) snackbar(R.string.configuration_cleanup_changed).show()
                            } finally { DataStore.releaseTestToken(token) }
                        }
                    }.setNegativeButton(R.string.no, null).show()
                if (review != null) {
                    duplicateCleanupDialog = dialog
                    dialog.setOnDismissListener { if (duplicateCleanupDialog === dialog) duplicateCleanupDialog = null }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                if (valid()) snackbar(R.string.configuration_cleanup_changed).show()
            }
        }
    }

    fun createSearchView(): SearchView = SearchView(requireContext()).apply {
        setOnQueryTextListener(this@ConfigurationFragment)
        if (!isBrowsingDuplicates) {
            searchScope.attach(this, { onSearchQueryChanged(query.toString()) }, { deleteCurrentSearchResults() })
        }
        // Review has exactly one scope: every still-available group in the locked cluster.
    }
    fun clearSearchQuery() = onSearchQueryChanged("")
    fun showKeyboard(v: View) {
        v.post { (context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.showSoftInput(v.findFocus() ?: v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
    }
    fun hideKeyboard() {
        (context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.hideSoftInputFromWindow(view?.windowToken, 0)
    }
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && view != null && ::groupPager.isInitialized) {
            groupPager.isUserInputEnabled = DataStore.swipeToSwitchGroup
        }
        if (hidden) {
            settleNodeUndo()
            groupActions.close()
            tabGroupPopup?.cancelImmediately()
            groupPillMotion?.finish()
            if (view != null && pageTransition != null) {
                // A retained page must not finish an old pager request under a later page slide.
                resetPageTransition()
                if (groupSelection.pendingId == null) {
                    val position = adapter.selectedGroupIndex
                    val tab = tabLayout.getTabAt(position)
                    if (tab != null && adapter.groupList.indices.contains(position)) {
                        groupPager.setCurrentItem(position, false)
                        if (!tab.isSelected) tabLayout.selectTab(tab, false)
                        tabLayout.settleSelection(position)
                    }
                }
            }
            topBar.collapseSearch()
            topBar.dismissGroupPicker(immediate = true)
            duplicateGroupPicker?.cancelImmediately()
            duplicateGroupPicker = null
            if (isBrowsingDuplicates) invalidateReviewActions(null)
        } else {
            if (isBrowsingDuplicates && duplicateBrowseScope == null) {
                duplicateBrowseScope = Any()
                updateLatencyOverlay()
            }
            applyPendingGroupSelection()
            resumeActiveLatencyTest()
        }
    }

    override fun onStop() {
        settleNodeUndo()
        groupActions.close()
        tabGroupPopup?.cancelImmediately()
        duplicatePickerLoad?.cancel()
        duplicatePickerLoad = null
        duplicateGroupPicker?.cancelImmediately()
        duplicateGroupPicker = null
        dismissReviewPopup()
        super.onStop()
    }

    override fun onKeyDown(ketCode: Int, event: KeyEvent): Boolean {
        val fragment = getCurrentGroupFragment()
        fragment?.configurationListView?.apply {
            if (!hasFocus()) requestFocus()
        }
        return super.onKeyDown(ketCode, event)
    }

    private val batchGroupSettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val groupId = result.data?.getLongExtra(GroupSettingsActivity.EXTRA_CREATED_GROUP_ID, 0L) ?: 0L
                (activity as? MainActivity)?.openConfigurationAt(groupId)
            }
        }

    private val importBatchFiles = registerForActivityResult(BatchLocalDocuments()) { files ->
        if (files.isEmpty() || select || isBrowsingDuplicates || view == null) return@registerForActivityResult
        when {
            files.size > BatchLocalDocuments.MAX_FILES ->
                snackbar(getString(R.string.batch_files_too_many, BatchLocalDocuments.MAX_FILES)).show()
            !BatchLocalDocuments.sizeIsAllowed(files) ->
                snackbar(R.string.batch_file_paths_too_long).show()
            files.any { !BatchLocalDocuments.isDocumentUri(it) } ->
                snackbar(R.string.batch_files_invalid).show()
            else -> launchBatchGroupSettings(files = files)
        }
    }

    private fun launchBatchGroupSettings(links: List<String> = emptyList(), files: List<Uri> = emptyList()) {
        if (select || isBrowsingDuplicates || view == null) return
        val context = context ?: return
        batchGroupSettings.launch(GroupSettingsActivity.batchIntent(context, links = links, files = files))
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { files ->
        if (files.isEmpty() || select || isBrowsingDuplicates) return@registerForActivityResult
        val owner = viewLifecycleOwnerLiveData.value ?: return@registerForActivityResult
        val resolver = context?.contentResolver ?: return@registerForActivityResult
        owner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    NodeFileSelection.process(files, DataStore::selectedGroupForImport) { uri, targetId, single ->
                        val file = LocalNodeDocument.readLocalFile(resolver, uri, LocalNodeDocument.MAX_ZIP_BYTES)
                        LocalNodeDocument.append(file, targetId, single)
                    }
                } ?: return@launch
                if (result.files > 0) selectGroupWhenReady(result.targetId)
                val message = when {
                    files.size > 1 -> getString(R.string.node_file_import_summary, result.files, result.nodes, result.skipped)
                    result.files == 0 -> getString(R.string.no_proxies_found_in_file)
                    else -> resources.getQuantityString(R.plurals.added, result.nodes, result.nodes)
                }
                snackbar(message).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SubscriptionFoundException) {
                (activity as? MainActivity)?.importSubscription(e.link.toUri())
            } catch (e: Exception) {
                snackbar(Protocols.sanitizeErrorMessage(e.readableMessage)).show()
            }
        }
    }

    internal suspend fun import(
        proxies: List<AbstractBean>, source: String? = null,
        sidebands: io.nekohasekai.sagernet.group.GroupYamlSidebands =
            io.nekohasekai.sagernet.group.GroupYamlSidebands.read(source),
        fileName: String? = null,
        targetId: Long = DataStore.selectedGroupForImport(),
    ) {
        require(source == null || source.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) {
            "Import source exceeds size limit"
        }
        io.nekohasekai.sagernet.group.GroupDnsManagement.importProfiles(targetId, proxies, sidebands, source, fileName)
        onMainDispatcher {
            selectGroupWhenReady(targetId)
            val ctx = context ?: return@onMainDispatcher
            if (!isAdded) return@onMainDispatcher
            snackbar(
                ctx.resources.getQuantityString(
                    R.plurals.added, proxies.size, proxies.size
                )
            ).show()
        }

    }

    private fun importClipboard(text: String) {
        if (text.isBlank()) {
            snackbar(getString(R.string.clipboard_empty)).show()
            return
        }
        val owner = viewLifecycleOwnerLiveData.value ?: return
        if (text.length <= 8192) ClipboardHttpImport.from(text)?.let { entry ->
            val host = activity as? MainActivity ?: return
            if (!entry.canBeHttpNode) host.launchNewGroup(entry.link)
            else {
                val label = if (DataStore.hideNodeAddress) AddressRedactor.scrub(entry.link) else entry.link
                MaterialAlertDialogBuilder(host).setTitle(R.string.subscription_import)
                    .setMessage(getString(R.string.subscription_import_message, label))
                    .setNeutralButton(R.string.menu_configuration) { _, _ ->
                        owner.lifecycleScope.launch(Dispatchers.IO) {
                            try {
                                val node = parseHttp(entry.link).apply { initializeDefaultValues() }
                                import(listOf(node))
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                onMainDispatcher { if (isAdded) snackbar(getString(R.string.no_proxies_found_in_clipboard)).show() }
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.yes) { _, _ -> host.launchNewGroup(entry.link) }
                    .showWithDialogBackdrop()
            }
            return
        }
        owner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                require(text.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) {
                    "Clipboard source exceeds size limit"
                }
                val proxies = RawUpdater.parseRaw(text)
                if (proxies.isNullOrEmpty()) onMainDispatcher {
                    if (isAdded) snackbar(getString(R.string.no_proxies_found_in_clipboard)).show()
                } else import(proxies, source = text)
            } catch (e: SubscriptionFoundException) {
                val uri = e.link.toUri()
                val link = uri.getQueryParameter("url")?.takeIf { it.isNotBlank() && it.length <= 8192 }
                onMainDispatcher {
                    val host = activity as? MainActivity ?: return@onMainDispatcher
                    if (link != null) {
                        val title = SubscriptionNames.fromLinkHints(uri.getQueryParameter("name"), uri.fragment)
                        host.launchNewGroup(link, title)
                    } else host.importSubscription(uri)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onMainDispatcher {
                    if (isAdded) snackbar(Protocols.sanitizeErrorMessage(e.readableMessage)).show()
                }
            }
        }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        // Review commands must originate in the scoped overflow, never in the toolbar's menu.
        if (isBrowsingDuplicates) return true
        return handleConfigurationAction(item)
    }

    private fun handleConfigurationAction(item: MenuItem, review: ReviewTarget? = null, menu: Menu = toolbar.menu): Boolean {
        val displayedId = review?.displayedGroupId ?: adapter.groupList.getOrNull(groupPager.currentItem)?.id
        when (item.itemId) {
            R.id.action_always_show_address -> {
                DataStore.alwaysShowAddress = !DataStore.alwaysShowAddress
                item.isChecked = DataStore.alwaysShowAddress
                refreshCardDisplay()
            }
            R.id.action_new_group -> (activity as? MainActivity)?.launchNewGroup()
            R.id.action_add_xhttp -> startActivity(Intent(requireContext(),
                moe.matsuri.nb4a.proxy.xhttp.XhttpSettingsActivity::class.java))

            R.id.action_scan_qr_code -> {
                startActivity(Intent(context, ScannerActivity::class.java))
            }

            R.id.action_import_clipboard -> importClipboard(SagerNet.getClipboardText())

            R.id.action_import_file -> {
                startFilesForResult(importFile, "*/*")
            }

            R.id.action_batch_import_links -> BatchSubscriptionLinksDialog.show(childFragmentManager, requireActivity() as AppCompatActivity)
            R.id.action_batch_import_files -> {
                try {
                    importBatchFiles.launch(arrayOf("*/*"))
                } catch (_: android.content.ActivityNotFoundException) {
                    snackbar(R.string.file_manager_missing).show()
                } catch (_: SecurityException) {
                    snackbar(R.string.file_manager_missing).show()
                }
            }

            R.id.action_new_socks -> {
                startActivity(Intent(requireActivity(), SocksSettingsActivity::class.java))
            }

            R.id.action_new_http -> {
                startActivity(Intent(requireActivity(), HttpSettingsActivity::class.java))
            }

            R.id.action_new_ssr -> {
                startActivity(Intent(requireActivity(), ShadowsocksRSettingsActivity::class.java))
            }

            R.id.action_new_ss -> {
                startActivity(Intent(requireActivity(), ShadowsocksSettingsActivity::class.java))
            }

            R.id.action_new_vmess -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java))
            }

            R.id.action_new_vless -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java).apply {
                    putExtra("vless", true)
                })
            }

            R.id.action_new_trojan -> {
                startActivity(Intent(requireActivity(), TrojanSettingsActivity::class.java))
            }

            R.id.action_new_trojan_go -> {
                startActivity(Intent(requireActivity(), TrojanGoSettingsActivity::class.java))
            }

            R.id.action_new_mieru -> {
                startActivity(Intent(requireActivity(), MieruSettingsActivity::class.java))
            }

            R.id.action_new_naive -> {
                startActivity(Intent(requireActivity(), NaiveSettingsActivity::class.java))
            }

            R.id.action_new_hysteria -> {
                startActivity(Intent(requireActivity(), HysteriaSettingsActivity::class.java))
            }

            R.id.action_new_tuic -> {
                startActivity(Intent(requireActivity(), TuicSettingsActivity::class.java))
            }

            R.id.action_new_juicity -> {
                startActivity(Intent(requireActivity(), JuicitySettingsActivity::class.java))
            }

            R.id.action_new_masque -> {
                startActivity(Intent(requireActivity(), io.nekohasekai.sagernet.ui.profile.MASQUESettingsActivity::class.java))
            }

            R.id.action_new_ssh -> {
                startActivity(Intent(requireActivity(), SSHSettingsActivity::class.java))
            }

            R.id.action_new_wg -> {
                startActivity(Intent(requireActivity(), WireGuardSettingsActivity::class.java))
            }

            R.id.action_new_shadowtls -> {
                startActivity(Intent(requireActivity(), ShadowTLSSettingsActivity::class.java))
            }

            R.id.action_new_anytls -> {
                startActivity(Intent(requireActivity(), moe.matsuri.nb4a.proxy.anytls.AnyTLSSettingsActivity::class.java))
            }
            R.id.action_new_snell -> {
                startActivity(Intent(requireActivity(), moe.matsuri.nb4a.proxy.snell.SnellSettingsActivity::class.java))
            }

            R.id.action_new_openvpn -> startActivity(Intent(requireActivity(), io.nekohasekai.sagernet.fmt.openvpn.OpenVPNSettingsActivity::class.java))
            R.id.action_new_openconnect -> startActivity(Intent(requireActivity(), io.nekohasekai.sagernet.fmt.openconnect.OpenConnectSettingsActivity::class.java))
            R.id.action_new_config -> {
                startActivity(Intent(requireActivity(), ConfigSettingActivity::class.java))
            }

            R.id.action_new_chain -> {
                startActivity(Intent(requireActivity(), ChainSettingsActivity::class.java))
            }

            R.id.action_update_subscription -> {
                val groupId = displayedId ?: return true
                viewLifecycleOwner.lifecycleScope.launch {
                    val group = withContext(Dispatchers.IO) { SagerDatabase.groupDao.getById(groupId) } ?: return@launch
                    if (review != null && !isCurrentReviewTarget(review)) return@launch
                    if (group.type == GroupType.SUBSCRIPTION) GroupUpdater.startUpdate(group, true)
                    else snackbar(R.string.group_not_subscription).show()
                }
            }

            R.id.action_group_private_dns -> {
                if (review == null) PrivateDnsDialogHelper.showForCurrentGroup(this, groupId = displayedId)
                else (activity as? MainActivity)?.let {
                    PrivateDnsDialogHelper.showManagerForReview(it, review.displayedGroupId) { isCurrentReviewTarget(review) }
                }
            }

            R.id.action_ip_query -> {
                val activity = requireActivity() as? AppCompatActivity ?: return false
                IpQueryDialog.show(activity)
                return true
            }

            R.id.action_order_origin, R.id.action_order_by_name, R.id.action_order_by_delay -> {
                val groupOrder = when (item.itemId) {
                    R.id.action_order_origin -> GroupOrder.ORIGIN
                    R.id.action_order_by_name -> GroupOrder.BY_NAME
                    else -> GroupOrder.BY_DELAY
                }
                displayedId?.let(::groupFragment)?.setGroupOrder(menu, groupOrder)
            }
            R.id.action_layout_single, R.id.action_layout_double -> {
                item.isChecked = true
                setConfigurationLayout(if (item.itemId == R.id.action_layout_double) 1 else 0)
            }
            R.id.action_order_custom -> {
                displayedId?.let(::groupFragment)?.toggleCustomOrder(menu)
            }
            R.id.action_node_filter -> {
                val groupId = displayedId ?: return true
                val enabled = templateGroups.toggleFilter(groupId) {
                    nodeFilterKeywords(requireContext())
                }
                if (enabled == null) {
                    item.isChecked = false
                    MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.node_custom_filter_required)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                } else {
                    item.isChecked = enabled
                }
            }
            R.id.action_hide_failed_nodes -> {
                DataStore.hideFailedNodeCards = !DataStore.hideFailedNodeCards
                item.isChecked = DataStore.hideFailedNodeCards
                refreshTemplateOrdering()
            }

            R.id.action_edit_subscription_config -> {
                openSubscriptionConfigFromMainMenu(displayedId)
            }

            R.id.action_clear_traffic_statistics -> {
                val groupId = displayedId ?: return true
                runOnDefaultDispatcher {
                    ProfileManager.clearTrafficCounters(groupId)
                }
            }

            R.id.action_connection_test_clear_results -> {
                val cleanupToken = DataStore.acquireTestToken()
                if (cleanupToken == 0) return true
                val cleanupGroup = displayedId
                if (cleanupGroup == null) { DataStore.releaseTestToken(cleanupToken); return true }
                runOnDefaultDispatcher {
                    try {
                        SagerDatabase.proxyDao.clearTestResults(cleanupGroup)
                        onMainDispatcher {
                            if (!isAdded || !::adapter.isInitialized) return@onMainDispatcher
                            adapter.groupFragments.values.forEach { it.adapter?.clearLatency(cleanupGroup) }
                        }
                    } finally { DataStore.releaseTestToken(cleanupToken) }
                }
            }

            R.id.action_connection_test_delete_unavailable, R.id.action_remove_duplicate -> {
                val groupId = displayedId ?: return true
                confirmCleanup(groupId, item.itemId == R.id.action_remove_duplicate, review)
            }

            R.id.action_connection_tcp_ping, R.id.action_connection_url_test -> return true
            R.id.action_tcp_ping_all, R.id.action_tcp_ping_failed, R.id.action_tcp_ping_untested,
            R.id.action_url_test_all, R.id.action_url_test_failed, R.id.action_url_test_untested -> {
                startReservedLatencyTest(item, review)
            }
        }
        return true
    }

    private fun showTabGroupMenu(anchor: View, group: ProxyGroup, review: ReviewTarget?) {
        fun valid() = isAdded && !isHidden && view != null && anchor.isAttachedToWindow &&
            adapter.containsItem(group.id) && if (review == null) !isBrowsingDuplicates else
                isCurrentReviewTarget(review) && group.id in duplicateGroupIds
        if (!valid()) return
        tabGroupPopup?.cancelImmediately()
        val context = requireContext()

        fun export(action: (GroupExportSelection) -> Unit) {
            val query = searchQueryText
            val matches = if (query.isBlank()) null else {
                val source = getCurrentGroupFragment()?.adapter
                val global = searchAcrossGroups
                source?.exportMatches(group.id, query, global) ?: run {
                    snackbar(R.string.node_export_search_pending).show()
                    return
                }
            }
            val hideFailed = DataStore.hideFailedNodeCards
            val customFilter = templateGroups.filters().enabled(group.id)
            val hiddenIds = pendingNodeDeletion.hiddenIds
            val owner = viewLifecycleOwnerLiveData.value ?: return
            owner.lifecycleScope.launch {
                val blocked = if (customFilter) withContext(Dispatchers.IO) {
                    nodeFilterKeywords(context.applicationContext)
                } else emptyList()
                if (valid()) action(GroupExportSelection(group.id, matches, hiddenIds, hideFailed, blocked))
            }
        }

        val menu = PopupMenu(anchor.context, anchor).apply { inflate(R.menu.configuration_group_quick_menu) }.menu
        val owner = viewLifecycleOwner
        var eligibility: Job? = null
        lateinit var popup: FlMenuPopup
        popup = FlMenuPopup(anchor, menu, onItem = action@{ item ->
            if (!valid()) return@action false
            when (item.itemId) {
                R.id.action_quick_edit_group -> context.startActivity(
                    Intent(context, GroupSettingsActivity::class.java)
                        .putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                )
                R.id.action_quick_edit_config -> openSubscriptionConfigFromMainMenu(group.id)
                R.id.action_quick_jump_group -> groupActions.openGroup(group.id)
                R.id.action_quick_replace_credentials -> showGroupCredentialSheet(
                    requireActivity() as AppCompatActivity, owner, group.id, ::valid)
                R.id.action_quick_export_clipboard -> export { groupActions.toClipboard(group.displayName(), it) }
                R.id.action_quick_export_file -> export { groupActions.toFile(group.displayName(), it) }
                R.id.action_quick_export_yaml -> groupActions.toYaml(group.displayName(), group.id)
                R.id.action_quick_clear_group -> {
                    if (review == null) groupActions.clear(group)
                    else MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)
                        .setMessage(R.string.clear_profiles_message)
                        .setPositiveButton(R.string.yes) { _, _ -> if (valid()) clearGroupNodes(group.id, review) }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
                R.id.action_quick_delete_group -> MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)
                    .setMessage(R.string.delete_group_prompt)
                    .setPositiveButton(R.string.yes) { _, _ -> if (valid()) groupActions.delete(group) }
                    .setNegativeButton(android.R.string.cancel, null).show()
                else -> return@action false
            }
            true
        }, onBeforeItem = null, onCancelled = null, onDismissed = {
            eligibility?.cancel()
            if (tabGroupPopup === popup) tabGroupPopup = null
        })
        tabGroupPopup = popup
        popup.show()
        eligibility = owner.lifecycleScope.launch {
            val hasYamlSource = withContext(Dispatchers.IO) { groupActions.hasRawYaml(group.id) }
            if (tabGroupPopup === popup && valid()) {
                popup.setItemVisible(R.id.action_quick_export_yaml, hasYamlSource)
                if (GroupCredentialStore.available(group.id)) {
                    popup.setItemEnabled(R.id.action_quick_replace_credentials, true)
                }
            }
        }
    }

    private var pendingLatencyRequest: LatencyTestRequest? = null
    private var pendingLatencyToken = 0
    private var latencyCleanupInProgress = false
    private fun latencyRequest(itemId: Int, review: ReviewTarget?): LatencyTestRequest? {
        val target = review?.displayedGroupId ?: adapter.groupList.getOrNull(groupPager.currentItem)?.id ?: return null
        val pair = when (itemId) {
            R.id.action_tcp_ping_all -> LatencyTestMethod.TCP to LatencyTestScope.ALL
            R.id.action_tcp_ping_failed -> LatencyTestMethod.TCP to LatencyTestScope.FAILED
            R.id.action_tcp_ping_untested -> LatencyTestMethod.TCP to LatencyTestScope.UNTESTED
            R.id.action_url_test_all -> LatencyTestMethod.URL to LatencyTestScope.ALL
            R.id.action_url_test_failed -> LatencyTestMethod.URL to LatencyTestScope.FAILED
            R.id.action_url_test_untested -> LatencyTestMethod.URL to LatencyTestScope.UNTESTED
            else -> return null
        }
        return LatencyTestRequest(target, pair.first, pair.second)
    }
    private fun reserveLatencyTestRequest(item: MenuItem, review: ReviewTarget? = null): Boolean {
        if (review == null && isBrowsingDuplicates || review != null && !isCurrentReviewTarget(review)) return false
        if (LatencyTestMenuPolicy.isCleanup(item.itemId) &&
            (DataStore.runningTest || pendingLatencyRequest != null)) return false
        val request = latencyRequest(item.itemId, review) ?: return true
        if (pendingLatencyRequest != null || latencyCleanupInProgress) return false
        val token = DataStore.acquireTestToken()
        if (token == 0) return false
        pendingLatencyToken = token
        pendingLatencyRequest = request
        latencyOverlay?.holdForRetest()
        return true
    }
    private fun cancelLatencyTestReservation() {
        val token = pendingLatencyToken
        pendingLatencyRequest = null
        pendingLatencyToken = 0
        if (token != 0) {
            latencyOverlay?.releaseRetestHold()
            DataStore.releaseTestToken(token)
        }
    }
    private fun startReservedLatencyTest(item: MenuItem, review: ReviewTarget?) {
        if (pendingLatencyRequest == null && !reserveLatencyTestRequest(item, review)) return
        val request = pendingLatencyRequest ?: return
        val token = pendingLatencyToken
        pendingLatencyRequest = null
        pendingLatencyToken = 0
        try {
            if (!DataStore.isTestTokenActive(token)) return
            if (review != null && (request.groupId != review.displayedGroupId || !isCurrentReviewTarget(review))) {
                DataStore.releaseTestToken(token)
                return
            }
            startLatencyBatch(request, token, review)
        } catch (e: Exception) {
            activeLatencyDialog?.takeIf { it.token == token }?.let {
                it.finishRetestPreparation(interrupted = true, showSummary = false)
                activeLatencyDialog = null
            }
            DataStore.releaseTestToken(token)
            Logs.w(e)
        } finally {
            latencyOverlay?.releaseRetestHold()
        }
    }
    private fun emptyLatencyMessage(scope: LatencyTestScope): Int = when (scope) {
        LatencyTestScope.ALL -> R.string.native_test_empty
        LatencyTestScope.FAILED -> R.string.native_no_failed
        LatencyTestScope.UNTESTED -> R.string.native_no_untested
    }
    /** Persist once, then merge only the latency fields into resident cards. */
    private suspend fun persistLatencyResults(test: TestDialog, token: Int, groupId: Long) {
        val live = test.cards ?: return
        if (live.counts().finished == 0 || !test.scopeIsCurrent() || !DataStore.isTestTokenActive(token)) return
        val saved = withContext(Dispatchers.IO) {
            traceLatency("NekoPro.latency.persist") {
                // Snapshot before taking the write lock. A single prepared UPDATE inside
                // the Room transaction avoids per-row DAO transactions and invalidations.
                val measurements = live.measurements()
                val results = HashMap<Long, LatencyMeasurement>()
                SagerDatabase.instance.withLatencyWriter { write ->
                    for (measured in measurements) {
                        if (!test.scopeIsCurrent() || !DataStore.isTestTokenActive(token)) throw SupersededLatencyResults()
                        if (write(measured.id, groupId, measured.status, measured.ping, measured.error)) {
                            results[measured.id] = measured
                        }
                    }
                    if (!test.scopeIsCurrent() || !DataStore.isTestTokenActive(token)) throw SupersededLatencyResults()
                }
                results
            }
        }
        withContext(Dispatchers.Main.immediate) {
            if (view == null || saved.isEmpty() || !test.scopeIsCurrent()) return@withContext
            // Never use a stale adapter captured by the worker. A recreated page may
            // already have loaded old rows while the previous view's write was pending.
            childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach {
                it.adapter?.acceptSavedLatency(groupId, saved)
            }
        }
    }

    private class SupersededLatencyResults : kotlinx.coroutines.CancellationException()

    // MainActivity still calls this on connect; topology refresh has been retired.
    fun onActiveNodeConnectedRefreshIp() = Unit

    /**
     * Opens the DoH Manager from the top-right toolbar menu.
     *
     * When the active tab is a subscription group, launches [PrivateDnsDialogHelper.showManagerForGroup]
     * directly with `autoInspectDns = true` so users land straight in subscription DoH detection/management.
     * When on a basic group (e.g. "My group") while subscription groups exist, lets the user either
     * configure manual DoH for the current group or jump straight into any subscription's DoH detector.
     */
    private fun openDohManagerFromMainMenu(targetGroupId: Long) {
        PrivateDnsDialogHelper.showForCurrentGroup(this, groupId = targetGroupId)
    }

    private fun openSubscriptionConfigFromMainMenu(groupId: Long?) {
        val host = activity as? MainActivity ?: return
        if (groupId != null) host.startActivity(SubscriptionConfigActivity.intent(host, groupId))
    }

    private fun setConfigurationLayout(mode: Int) {
        if (DataStore.profileLayoutMode == mode) return
        DataStore.profileLayoutMode = mode
        childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach { it.applyLayoutMode() }
    }

    private fun updateLatencyOverlay() {
        if (select) {
            latencyOverlay?.release()
            latencyOverlay = null
            return
        }
        if (latencyOverlay != null) return
        val anchor = view?.findViewById<View>(R.id.group_list_foreground) ?: return
        val windowContent = requireActivity().findViewById<FrameLayout>(android.R.id.content)
        val cardInset = resources.getDimensionPixelSize(R.dimen.configuration_card_top_padding) +
            resources.getDimensionPixelSize(R.dimen.rule_card_vertical_margin)
        latencyOverlay = LatencyTestOverlay(windowContent, anchor,
            cardList = { getCurrentGroupFragment()?.view?.findViewById(R.id.configuration_list) },
            fallbackCardInset = cardInset,
        ) { activeLatencyDialog?.cancel(showSummary = true) }
        activeLatencyDialog?.let { if (it.isVisible()) it.renderProgress(it.counts()) }
    }

    private var latencyOverlay: LatencyTestOverlay? = null
    private var activeLatencyDialog: TestDialog? = null
    // Main-thread index of attached cards, including duplicates while pages transition.
    private var cardLatencyResults: CardLatencyResults<LatencyMeasurement>? = null
    private val attachedLatencyCards = HashMap<Long, MutableSet<GroupFragment.ConfigurationHolder>>()

    private val cardLatencyRenderQueue = CardLatencyRenderQueue<GroupFragment.ConfigurationHolder>(
        postFrame = { view?.postOnAnimation(it) },
        removeFrame = { view?.removeCallbacks(it) },
    ) { holder, animate ->
        traceLatency("NekoPro.latency.card") { holder.refreshLatency(animate = animate, deferPending = false) }
    }

    private var latencyMenuTransitionRunning = false
    private var latencyCardsPaused = false

    internal fun setLatencyMenuTransitionRunning(running: Boolean) {
        if (latencyMenuTransitionRunning == running) return
        latencyMenuTransitionRunning = running
        syncLatencyQueue()
        if (!running && view != null) childFragmentManager.fragments.filterIsInstance<GroupFragment>().forEach {
            it.adapter?.scheduleLatencyOrder()
        }
    }

    private fun syncLatencyQueue() {
        // Limit visible status updates per frame even while dragging. Only the menu
        // transition needs to suspend them; scroll-idle still gates sorting and fades.
        val pause = latencyMenuTransitionRunning
        if (latencyCardsPaused == pause) return
        latencyCardsPaused = pause
        cardLatencyRenderQueue.setPaused(pause)
        if (pause && cardLatencyResults != null) {
            attachedLatencyCards.values.forEach { holders ->
                holders.forEach { holder ->
                    holder.settleLatencyMotion()
                    cardLatencyRenderQueue.enqueue(holder, animate = false)
                }
            }
        }
    }

    private fun enqueueAttachedLatencyCards(animate: Boolean) {
        if (view == null) return
        syncLatencyQueue()
        attachedLatencyCards.values.forEach { holders ->
            holders.forEach { cardLatencyRenderQueue.enqueue(it, animate) }
        }
    }

    private fun enqueueLatencyChanges(changes: Map<Long, LatencyMeasurement>) {
        syncLatencyQueue()
        // Late/offscreen cards read the current result at bind/attach; only attached cards need work.
        if (changes.size < attachedLatencyCards.size) {
            changes.forEach { (id, result) ->
                attachedLatencyCards[id]?.forEach { cardLatencyRenderQueue.enqueue(it, result.status == 1) }
            }
        } else {
            attachedLatencyCards.forEach { (id, holders) ->
                changes[id]?.let { result -> holders.forEach { cardLatencyRenderQueue.enqueue(it, result.status == 1) } }
            }
        }
    }

    fun minimizeActiveLatencyTest() { activeLatencyDialog?.minimize() }
    fun resumeActiveLatencyTest() { activeLatencyDialog?.resume() }

    private enum class LatencyUiState { VISIBLE, MINIMIZED, ENDED }

    // Only the fragment's main dispatcher reads or mutates this state. Probe workers
    // only touch their own entity and the synchronized CardLatencyResults.
    private inner class TestDialog(
        val token: Int,
        private val owner: androidx.lifecycle.LifecycleOwner,
        private val notificationTitle: String,
        private val review: ReviewTarget?,
    ) {
        lateinit var job: Job
        private var state = LatencyUiState.VISIBLE
        private var notification: ConnectionTestNotification? = null
        private var retestOverlay: LatencyTestOverlay? = null
        private var proxyN = 0
        var cards: CardLatencyResults<LatencyMeasurement>? = null
            private set
        private var lastNotification = 0L

        // The write transaction runs off main; only read the volatile generation there.
        fun scopeIsCurrent() = review == null || duplicateBrowseScope === review.scope
        fun ownsView() = viewLifecycleOwnerLiveData.value === owner && view != null
        fun canPublish() = ownsView() && activeLatencyDialog === this &&
            (review == null || isCurrentReviewTarget(review)) &&
            state != LatencyUiState.ENDED && DataStore.isTestTokenActive(token)
        fun isVisible() = state == LatencyUiState.VISIBLE

        fun beginRetest() {
            if (!isVisible() || !canPublish()) return
            val overlay = latencyOverlay ?: return
            if (overlay.beginRetest()) retestOverlay = overlay
        }

        fun finishRetestPreparation(interrupted: Boolean, showSummary: Boolean) {
            val overlay = retestOverlay
            retestOverlay = null
            if (overlay != null && overlay === latencyOverlay && activeLatencyDialog === this) {
                overlay.finishRetestPreparation(interrupted, showSummary)
            }
        }

        fun minimize() {
            if (!canPublish() || !isVisible()) return
            val context = context?.applicationContext ?: return
            state = LatencyUiState.MINIMIZED
            notification = ConnectionTestNotification(context, notificationTitle)
            renderProgress(counts())
        }

        fun resume() {
            if (!canPublish() || state != LatencyUiState.MINIMIZED) return
            state = LatencyUiState.VISIBLE
            stopNotification()
            renderProgress(counts())
        }

        private fun stopNotification() {
            notification?.updateNotification(0, 0, true)
            notification = null
        }

        fun cancel(showSummary: Boolean) {
            if (state == LatencyUiState.ENDED) return
            job.cancel()
            end(showSummary, interrupted = true)
        }

        fun end(showSummary: Boolean, interrupted: Boolean) {
            if (state == LatencyUiState.ENDED) return
            val show = showSummary && canPublish()
            state = LatencyUiState.ENDED
            stopNotification()
            stopCards()
            finishRetestPreparation(interrupted, show)
            if (show && proxyN > 0) {
                val counts = counts()
                latencyOverlay?.completed(counts.success, counts.failed, interrupted)
            }
        }

        fun counts() = cards?.counts() ?: CardLatencyResults.Counts(0, 0)

        fun startCards(ids: Set<Long>): CardLatencyResults<LatencyMeasurement> {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val live = CardLatencyResults<LatencyMeasurement>(ids, { task, delay ->
                main.postDelayed(task, delay)
            }, main::removeCallbacks) { frame ->
                if (canPublish()) {
                    traceLatency("NekoPro.latency.publish") {
                        enqueueLatencyChanges(frame.changes)
                        renderProgress(frame.counts)
                    }
                }
            }
            proxyN = ids.size
            cards = live
            cardLatencyResults = live
            renderProgress(live.counts())
            enqueueAttachedLatencyCards(animate = true)
            return live
        }

        fun stopCards() {
            val live = cards ?: return
            if (live.stop() && cardLatencyResults === live) enqueueAttachedLatencyCards(animate = false)
        }

        fun releaseCards() {
            val live = cards ?: return
            if (cardLatencyResults === live) {
                cardLatencyResults = null
                enqueueAttachedLatencyCards(animate = false)
            }
            cards = null
        }

        fun renderProgress(counts: CardLatencyResults.Counts) {
            if (proxyN == 0) return
            if (state == LatencyUiState.VISIBLE) {
                latencyOverlay?.running(counts.finished, proxyN, counts.failed)
            } else if (state == LatencyUiState.MINIMIZED) {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastNotification >= 250L) {
                    lastNotification = now
                    notification?.updateNotification(counts.finished, proxyN, counts.finished >= proxyN)
                }
            }
        }
    }

    internal data class LatencyMeasurement(val id: Long, val status: Int, val ping: Int, val error: String?) {
        // Live measurements are constructed on probe workers, not during card rendering.
        val failure = if (status > 1) LatencyFailure.fromSavedError(error) else null
    }

    private suspend fun finishLatencyTest(test: TestDialog, groupId: Long, completed: Boolean, recording: Boolean) {
        withContext(NonCancellable) {
            try {
                test.end(showSummary = true, interrupted = !completed)
                // Hold the batch token until workers have joined, results are persisted,
                // and the old view's state is retired. Teardown never releases another run's token.
                persistLatencyResults(test, test.token, groupId)
            } catch (_: SupersededLatencyResults) {
                // Roll back if the generation was invalidated during the write.
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                if (activeLatencyDialog === test) activeLatencyDialog = null
                try {
                    test.releaseCards()
                } finally {
                    try {
                        if (recording) withContext(Dispatchers.IO) { CrashReports.setLatencyDiagnostic(app, null) }
                    } finally {
                        DataStore.releaseTestToken(test.token)
                    }
                }
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startLatencyBatch(request: LatencyTestRequest, token: Int, review: ReviewTarget?) {
        val owner = viewLifecycleOwnerLiveData.value
        if (!isAdded || view == null || owner == null ||
            owner.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.DESTROYED
        ) {
            DataStore.releaseTestToken(token)
            return
        }
        val visibleGroup = adapter.groupList.getOrNull(groupPager.currentItem)
        val title = getString(R.string.connection_test)
        val notificationTitle = visibleGroup?.takeIf { it.id == request.groupId }
            ?.let { "[${it.displayName()}] $title" } ?: title
        val test = TestDialog(token, owner, notificationTitle, review)
        activeLatencyDialog = test
        // Schedule onto main after the handle is fully assigned. ATOMIC ensures disposal
        // still runs when the view lifecycle cancels before the first dispatch.
        test.job = owner.lifecycleScope.launch(Dispatchers.Main + CoroutineExceptionHandler { _, error -> Logs.w(error) },
            start = CoroutineStart.ATOMIC) {
            var completed = false
            var recording = false
            try {
                ensureActive()
                val isTcp = request.method == LatencyTestMethod.TCP
                recording = true
                val (ids, targets) = withContext(Dispatchers.IO) {
                    CrashReports.setLatencyDiagnostic(app, isTcp)
                    val dao = SagerDatabase.proxyDao
                    val blocked = NodeFilterPolicy.activeKeywords(templateGroups.filters().enabled(request.groupId)) {
                        nodeFilterKeywords(SagerNet.application)
                    }
                    val eligible = if (!isTcp && blocked.isEmpty()) {
                        // The URL test accepts every protocol. Skip the second decode of
                        // every bean when eligibility can be decided from the ID/status alone.
                        traceLatency("NekoPro.latency.targets") {
                            if (request.scope == LatencyTestScope.ALL) dao.getIdsByGroup(request.groupId)
                            else dao.getLatencyTargets(request.groupId).mapNotNull { target ->
                                target.id.takeIf { LatencyTestStatus.matches(target.status, request.scope) }
                            }
                        }
                    } else {
                        LatencyTargetSnapshot.collect(dao.getIdsByGroup(request.groupId), dao::getEntities) { page ->
                            LatencyTestSelector.select(page, request) {
                                (blocked.isEmpty() || !NodeNameSearch.hidden(it.displayName(), blocked)) &&
                                    (!isTcp || it.requireBean().canTCPing())
                            }.map { it.id }
                        }
                    }
                    eligible to eligible.toHashSet()
                }
                if (!test.canPublish()) return@launch
                if (ids.isEmpty()) {
                    latencyOverlay?.empty(getString(emptyLatencyMessage(request.scope)))
                    return@launch
                }
                val concurrency = withContext(Dispatchers.IO) { DataStore.connectionTestConcurrent }
                val tcp = if (isTcp) withContext(Dispatchers.IO) {
                    SagerDatabase.groupDao.getById(request.groupId)?.let {
                        TcpLatencyTest(it, DataStore.connectionTestTimeoutMs)
                    }
                } ?: return@launch else null
                val url = if (isTcp) null else withContext(Dispatchers.IO) {
                    UrlTest.forBatch(DataStore.connectionTestUrlForGroup(request.groupId))
                }
                if (!test.canPublish()) return@launch
                val live = traceLatency("NekoPro.latency.showBatch") { test.startCards(targets) }
                // Give attached cards a traversal before probe fan-out. A paused or
                // throttled window cannot indefinitely block the batch.
                if (test.isVisible() && view?.isShown == true) {
                    withTimeoutOrNull(100L) { awaitFrame(); awaitFrame() }
                }
                if (!test.canPublish()) return@launch
                LatencyBatch.run(ids, concurrency, { test.scopeIsCurrent() && DataStore.isTestTokenActive(token) }) { id ->
                    var previousPing = 0
                    val result = try {
                        val profile = SagerDatabase.proxyDao.getById(id)?.takeIf { it.groupId == request.groupId }
                            ?: return@run // Deleted or moved before this worker acquired a slot.
                        previousPing = profile.ping
                        val ping = if (tcp != null) {
                            tcp.doTest(profile.requireBean())
                        } else checkNotNull(url).doTest(profile)
                        LatencyMeasurement(id, 1, ping, "")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val message = Protocols.sanitizeErrorMessage(e.readableMessage)
                        val (status, error) = when {
                            !isTcp -> 3 to message
                            e is TcpLatencyTest.NameNotResolved -> 2 to app.getString(R.string.connection_test_domain_not_found)
                            e is SocketTimeoutException -> 2 to "timeout"
                            message.contains("ECONNREFUSED") -> 2 to app.getString(R.string.connection_test_refused)
                            message.contains("ENETUNREACH") -> 2 to app.getString(R.string.connection_test_unreachable)
                            else -> 3 to message
                        }
                        LatencyMeasurement(id, status, previousPing, error)
                    }
                    if (DataStore.isTestTokenActive(token)) live.complete(id, result, result.status == 1)
                }
                completed = true
            } finally {
                finishLatencyTest(test, request.groupId, completed, recording)
            }
        }
        // Take over the summary before target selection/probe setup suspends off main.
        test.beginRetest()
    }

    private companion object {
        inline fun <T> traceLatency(section: String, block: () -> T): T {
            android.os.Trace.beginSection(section)
            return try { block() } finally { android.os.Trace.endSection() }
        }

        const val STATE_PENDING_GROUP = "pending_configuration_group"
    }

    inner class GroupPagerAdapter : FragmentStateAdapter(this),
        ProfileManager.Listener,
        GroupManager.Listener {

        var selectedGroupIndex = 0
        var groupList: ArrayList<ProxyGroup> = ArrayList()
        var groupFragments: HashMap<Long, GroupFragment> = HashMap()

        private var reloadJob: Job? = null
        private var allGroups: List<ProxyGroup> = emptyList()

        private fun groupsInScope(): ArrayList<ProxyGroup> = if (isBrowsingDuplicates) {
            val byId = allGroups.associateBy { it.id }
            ArrayList(duplicateGroupIds.mapNotNull(byId::get))
        } else ArrayList(allGroups)

        fun applyBrowseScope() {
            groupPillMotion?.finish()
            tabLongPressBindings.values.forEach { it.unbind() }
            tabLongPressBindings.clear()
            tabLayout.removeAllTabs()
            groupTabs.clear()
            applyScopedGroups(groupsInScope())
        }

        private fun applyScopedGroups(groups: ArrayList<ProxyGroup>) {
            val preferred = groupSelection.pendingId ?: groupList.getOrNull(groupPager.currentItem)?.id
                ?: duplicateBrowse?.groupId ?: DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L)
            val ids = groups.map { it.id }
            groupSelection.restore(ids, preferred)
            // Keep an explicit request while the initial/return snapshot hasn't arrived.
            if (ids.isEmpty() && preferred > 0L) groupSelection.request(preferred)
            restoringPager = true
            try {
                resetPageTransition()
                selectedGroupIndex = groupSelection.pendingPosition(ids)
                replaceGroups(groups)
            } finally {
                restoringPager = false
            }
            applyPendingGroupSelection()
        }
        // Restore and ordinary insertion both add IDs, so keep the restore cause.
        private val restoredGroups = mutableSetOf<Long>()
        private val recentlyRemovedGroups = LinkedHashSet<Long>()

        fun reload() {
            val owner = viewLifecycleOwnerLiveData.value ?: return
            val reviewReload = isBrowsingDuplicates
            reloadJob?.cancel()
            reloadJob = owner.lifecycleScope.launch {
                val newGroupList = withContext(Dispatchers.IO) {
                    var groups = ArrayList(SagerDatabase.groupDao.allGroups())
                    if (groups.isEmpty() && !reviewReload) {
                        SagerDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
                        groups = ArrayList(SagerDatabase.groupDao.allGroups())
                    }
                    if (groups.size > 1) {
                        val visible = groups.filterNot { it.ungrouped && SagerDatabase.proxyDao.countByGroup(it.id) == 0L }
                        groups = ArrayList(visible.ifEmpty { groups.take(1) })
                    }
                    groups
                }
                if (viewLifecycleOwnerLiveData.value !== owner || adapter !== this@GroupPagerAdapter) return@launch
                allGroups = newGroupList
                val nextGroups = if (isBrowsingDuplicates) groupsInScope() else newGroupList
                val ids = nextGroups.map { it.id }
                val oldIds = groupList.map { it.id }
                // A generic reload can observe a committed deletion before its callback.
                val visibleIds = ids.toHashSet()
                val removed = groupList.filter { it.id !in visibleIds }.map { it.id }
                // An unrelated reload can also be the first to observe a restored ID.
                val restored = ids.any { it !in oldIds && (it in restoredGroups || it in recentlyRemovedGroups) }
                restoredGroups.clear()
                recentlyRemovedGroups.removeAll(visibleIds)
                recentlyRemovedGroups.addAll(removed)
                while (recentlyRemovedGroups.size > 64) recentlyRemovedGroups.remove(recentlyRemovedGroups.first())
                if (removed.isNotEmpty() || restored) {
                    val current = oldIds.getOrNull(groupPager.currentItem)
                    val selectedWasRemoved = current != null && current in removed
                    val keepId = groupSelection.pendingId?.takeIf(visibleIds::contains) ?: if (current != null && selectedWasRemoved) {
                        groupAfterRemoval(oldIds.filter { it == current || it in visibleIds }, current, current)
                    } else current
                    applyGroupMutation(nextGroups, keepId, selectedWasRemoved)
                    return@launch
                }

                // Profile-only refreshes must not interrupt a running strip animation.
                if (oldIds == ids && groupSelection.pendingId == null) {
                    groupList = nextGroups
                    syncGroupTabs()
                    return@launch
                }
                groupPillMotion?.finish()
                if (isBrowsingDuplicates) {
                    applyScopedGroups(nextGroups)
                    return@launch
                }
                // Resolve against the arriving list using the latest selection, not a stale DB snapshot.
                val preferred = duplicateBrowse?.groupId ?: selectedItem?.groupId
                    ?: DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L)
                groupSelection.restore(ids, preferred)
                restoringPager = true
                try {
                    resetPageTransition()
                    selectedGroupIndex = groupSelection.pendingPosition(ids)
                    replaceGroups(newGroupList)
                } finally {
                    restoringPager = false
                }
                applyPendingGroupSelection()
            }
        }

        private fun replaceGroups(groups: ArrayList<ProxyGroup>): Map<Long, TabLayout.Tab> {
            groupList = groups
            val ids = groups.mapTo(HashSet()) { it.id }
            groupFragments.keys.retainAll(ids)
            val tabs = syncGroupTabs()
            notifyDataSetChanged()
            view?.findViewById<View>(R.id.group_tab_bar)?.isGone = groups.isEmpty()
            view?.findViewById<View>(R.id.native_topbar_groups)?.isGone = select
            toolbar.elevation = 0F
            return tabs
        }

        private fun applyGroupMutation(groups: ArrayList<ProxyGroup>, keepId: Long?, revealSelection: Boolean) {
            val ids = groups.map { it.id }
            val selectedId = keepId?.takeIf(ids::contains) ?: ids.firstOrNull()
            val position = ids.indexOf(selectedId)
            val before = groupTabs.entries.sortedBy { it.value.position }.associate { it.key to it.value }
            groupSelectionPreDraw?.removeListener()
            groupSelectionPreDraw = null
            restoringPager = true
            try {
                selectedGroupIndex = position
                val replace = {
                    resetPageTransition()
                    replaceGroups(groups)
                }
                val align = {
                    if (position >= 0) {
                        if (groupPager.currentItem != position) groupPager.setCurrentItem(position, false)
                        val tab = tabLayout.getTabAt(position)
                        if (tab?.isSelected == false) tabLayout.selectTab(tab, false)
                        for ((id, item) in groupTabs) item.view.isSelected = id == selectedId
                    }
                }
                val motion = groupPillMotion
                if (motion != null && !isHidden && tabLayout.canAnimateContent() && before.isNotEmpty()) {
                    motion.change(before, ids, selectedId, revealSelection, replace, align)
                } else {
                    motion?.finish()
                    replace()
                    align()
                    tabLayout.settleSelection(position)
                    if (revealSelection && position >= 0) {
                        tabLayout.doOnPreDraw {
                            if (!tabLayout.isViewportLocked && groupPager.currentItem == position &&
                                groupList.getOrNull(position)?.id == selectedId
                            ) tabLayout.scrollTo(tabLayout.selectionScrollX(position), 0)
                        }
                    }
                }
                if (selectedId != null) {
                    groupSelection.pendingId?.let(groupSelection::complete)
                    onGroupPageSettled(position)
                }
            } finally {
                restoringPager = false
            }
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun createFragment(position: Int): Fragment {
            return GroupFragment().apply {
                proxyGroup = groupList[position]
                arguments = Bundle().apply { putLong(GroupFragment.ARG_GROUP_ID, proxyGroup.id) }
                groupFragments[proxyGroup.id] = this
                if (position == selectedGroupIndex) {
                    selected = true
                }
            }
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        override fun containsItem(itemId: Long): Boolean {
            return groupList.any { it.id == itemId }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            onMainDispatcher { if (view != null && adapter === this@GroupPagerAdapter) reload() }
        }

        override suspend fun groupRestored(group: ProxyGroup) {
            onMainDispatcher {
                if (view == null || adapter !== this@GroupPagerAdapter) return@onMainDispatcher
                restoredGroups.add(group.id)
                reload()
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            onMainDispatcher {
                if (view == null || adapter !== this@GroupPagerAdapter) return@onMainDispatcher
                reload()
            }
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            tabLayout.post {
                if (view == null || adapter !== this@GroupPagerAdapter) return@post
                allGroups = allGroups.map { if (it.id == group.id) group else it }
                val index = groupList.indexOfFirst { it.id == group.id }
                if (index < 0) return@post
                val orderChanged = groupList[index].userOrder != group.userOrder
                groupList[index] = group
                if (orderChanged) reload() else {
                    groupTabs[group.id]?.let { tab ->
                        if (tab.text != group.displayName()) bindGroupTab(tab, group)
                        else bindTabUpdate(tab, group)
                    }
                }
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            tabLayout.post {
                if (view != null && adapter === this@GroupPagerAdapter && !containsItem(groupId)) reload()
            }
        }

        override suspend fun onAdd(profile: ProxyEntity) {
            onMainDispatcher {
                if (view == null || adapter !== this@GroupPagerAdapter || containsItem(profile.groupId)) return@onMainDispatcher
                if (!select && duplicateBrowse == null && groupSelection.pendingId == null) DataStore.selectedGroup = profile.groupId
                reload()
            }
        }

        override suspend fun onTrafficBatch(rows: Map<Long, TrafficData>) = Unit

        override suspend fun onUpdated(data: TrafficData) = Unit

        override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) = Unit

        override suspend fun onRemoved(groupId: Long, profileId: Long) {
            val ungrouped = onMainDispatcher { groupList.any { it.id == groupId && it.ungrouped } }
            if (ungrouped && SagerDatabase.proxyDao.countByGroup(groupId) == 0L) onMainDispatcher {
                if (view != null && adapter === this@GroupPagerAdapter) reload()
            }
        }
    }

    class GroupFragment : Fragment() {

        companion object {
            internal const val ARG_GROUP_ID = "configuration.group.id"
        }

        lateinit var proxyGroup: ProxyGroup
        var selected = false

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?,
        ): View {
            return LayoutProfileListBinding.inflate(inflater).root
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            if (::proxyGroup.isInitialized) outState.putLong(ARG_GROUP_ID, proxyGroup.id)
        }

        var adapter: ConfigurationAdapter? = null

        private val isDuplicateBrowse: Boolean
            get() = (parentFragment as? ConfigurationFragment)?.duplicateBrowse != null

        private val isEnabled: Boolean
            get() {
                return DataStore.serviceState.let { it.canStop || it == BaseService.State.Stopped }
            }

        lateinit var layoutManager: LinearLayoutManager
        lateinit var configurationListView: RecyclerView
        private var cardTouchHelper: ItemTouchHelper? = null
        private var cardDrag: NodeCardDragCallback? = null

        val select by lazy {
            try {
                (parentFragment as ConfigurationFragment).select
            } catch (e: Exception) {
                Logs.e(e)
                false
            }
        }
        val selectedItem by lazy {
            try {
                (parentFragment as ConfigurationFragment).selectedItem
            } catch (e: Exception) {
                Logs.e(e)
                null
            }
        }

        override fun onResume() {
            super.onResume()

            if (adapter == null) return
            applyLayoutMode(animate = false)
            checkOrderMenu()
            configurationListView.requestFocus()
        }

        fun applyLayoutMode(animate: Boolean = true) {
            if (!::configurationListView.isInitialized || view == null) return
            val list = configurationListView as ConfigurationNodeList
            val dual = DataStore.profileLayoutMode == 1
            val old = list.layoutManager as? LinearLayoutManager
            if (old != null && (old is GridLayoutManager) == dual) {
                list.finishLayoutChange()
                return
            }
            cancelCardDrag()
            list.transitionLayout(animate && old != null &&
                (parentFragment as? ConfigurationFragment)?.getCurrentGroupFragment() === this) {
                val anchor = old?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
                val offset = old?.let { manager ->
                    manager.findViewByPosition(anchor)?.let {
                        manager.getDecoratedTop(it) - (it.layoutParams as RecyclerView.LayoutParams).topMargin - list.paddingTop
                    }
                } ?: 0
                list.itemAnimator?.endAnimations()
                layoutManager = if (dual) NodeCardGridLayoutManager(list) else FixedLinearLayoutManager(list)
                list.layoutManager = layoutManager
                if (anchor != RecyclerView.NO_POSITION) layoutManager.scrollToPositionWithOffset(anchor, offset)
                adapter?.notifyDataSetChanged()
            }
        }

        fun refreshAddresses(animate: Boolean, force: Boolean = false) {
            adapter?.refreshAddresses(animate && !DataStore.hideNodeAddress && configurationListView.canAnimateContent(), force)
        }

        private var baseCardTopPadding = 0

        fun applyGroupHeader(height: Int, capsuleBottom: Int) {
            if (!::configurationListView.isInitialized) return
            val list = configurationListView
            list.setPaddingRelative(list.paddingStart, baseCardTopPadding + height, list.paddingEnd, list.paddingBottom)
            (list as ConfigurationNodeList).setGroupCapsuleBottom(capsuleBottom)
        }

        internal fun refreshTemplateOrdering() {
            if (::proxyGroup.isInitialized && view != null) {
                cancelCardDrag()
                adapter?.cancelSearch()
                adapter?.reloadProfiles()
            }
        }

        private var menuOrderWrite: Pair<Int, Job>? = null

        private fun localMenuOrder(fallback: Int) = menuOrderWrite?.takeIf { it.second.isActive }?.first ?: fallback

        internal fun menuOrder(fallback: Int) = templateGroups.order(localMenuOrder(fallback))

        internal fun toggleCustomOrder(menu: Menu) {
            if (!::proxyGroup.isInitialized) return
            val local = localMenuOrder(proxyGroup.order)
            if (templateGroups.toggleGlobalCustom()) {
                ConfigurationOrderMenu.apply(menu, templateGroups.order(local))
            } else persistLocalOrder(menu, if (NodeCardOrder.isCustom(local)) GroupOrder.ORIGIN else GroupOrder.CUSTOM)
        }

        internal fun setGroupOrder(menu: Menu, order: Int) {
            if (!::proxyGroup.isInitialized) return
            templateGroups.deselectGlobalCustom()
            persistLocalOrder(menu, order)
        }

        private fun persistLocalOrder(menu: Menu, order: Int) {
            ConfigurationOrderMenu.apply(menu, order)
            cancelCardDrag()
            val id = proxyGroup.id
            val previous = menuOrderWrite?.second
            menuOrderWrite = order to runOnDefaultDispatcher {
                previous?.join()
                NodeCardOrderStore.awaitPending()
                val group = SagerDatabase.groupDao.getById(id) ?: return@runOnDefaultDispatcher
                if (group.order != order) {
                    group.order = order
                    GroupManager.updateGroup(group)
                }
            }
        }

        fun checkOrderMenu() {
            if (select || isDuplicateBrowse || !::proxyGroup.isInitialized) return

            val pf = parentFragment as? ToolbarFragment ?: return
            val menu = pf.toolbar.menu
            val origin = menu.findItem(R.id.action_order_origin)
            val byName = menu.findItem(R.id.action_order_by_name)
            val byDelay = menu.findItem(R.id.action_order_by_delay)
            menu.findItem(R.id.action_hide_failed_nodes)?.isChecked = DataStore.hideFailedNodeCards
            ConfigurationOrderMenu.apply(menu, menuOrder(proxyGroup.order))

            val layoutSingle = menu.findItem(R.id.action_layout_single)
            val layoutDouble = menu.findItem(R.id.action_layout_double)
            if (DataStore.profileLayoutMode == 1) {
                layoutDouble?.isChecked = true
            } else {
                layoutSingle?.isChecked = true
            }

            fun updateLayout(mode: Int) {
                (parentFragment as? ConfigurationFragment)?.setConfigurationLayout(mode)
            }

            origin?.setOnMenuItemClickListener {
                setGroupOrder(menu, GroupOrder.ORIGIN)
                true
            }
            byName?.setOnMenuItemClickListener {
                setGroupOrder(menu, GroupOrder.BY_NAME)
                true
            }
            byDelay?.setOnMenuItemClickListener {
                setGroupOrder(menu, GroupOrder.BY_DELAY)
                true
            }
            layoutSingle?.setOnMenuItemClickListener {
                it.isChecked = true
                updateLayout(0)
                true
            }
            layoutDouble?.setOnMenuItemClickListener {
                it.isChecked = true
                updateLayout(1)
                true
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            if (::proxyGroup.isInitialized) {
                bindGroupView(view)
            } else {
                // Full group metadata, including imported DNS/Hosts, can exceed Binder's
                // saved-state limit. Restore only the stable ID and read the row off main.
                val id = arguments?.getLong(ARG_GROUP_ID)?.takeIf { it > 0L }
                    ?: savedInstanceState?.getLong(ARG_GROUP_ID)?.takeIf { it > 0L }
                    ?: savedInstanceState?.getParcelable<ProxyGroup>("proxyGroup")?.id ?: return
                viewLifecycleOwner.lifecycleScope.launch {
                    val restored = withContext(Dispatchers.IO) { SagerDatabase.groupDao.getById(id) } ?: return@launch
                    ensureActive()
                    if (!isAdded || this@GroupFragment.view !== view) return@launch
                    proxyGroup = restored
                    bindGroupView(view)
                    if (isResumed) checkOrderMenu()
                }
            }
        }

        private fun bindGroupView(view: View) {
            if (!isAdded || this.view !== view) return
            cancelCardDrag()
            cardTouchHelper?.attachToRecyclerView(null)
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }
            configurationListView = view.findViewById(R.id.configuration_list)
            val list = configurationListView
            // Reserve space only on pages that have the VPN control bar.
            ViewCompat.setOnApplyWindowInsetsListener(list) { _, insets ->
                applyBottomPadding(insets)
                insets
            }
            applyBottomPadding(ViewCompat.getRootWindowInsets(list))
            ViewCompat.requestApplyInsets(list)
            baseCardTopPadding = list.resources.getDimensionPixelSize(R.dimen.configuration_card_top_padding)
            val parent = parentFragment as? ConfigurationFragment
            (list as ConfigurationNodeList).setPageThumbSuppressed(parent?.suppressPageThumb(proxyGroup.id) == true)
            applyGroupHeader(parent?.groupHeaderHeight ?: 0, parent?.groupCapsuleBottom ?: 0)
            applyLayoutMode()
            val cold = parent?.coldPageId == proxyGroup.id
            adapter = ConfigurationAdapter(cold)
            list.onLatencyIdleChanged = { idle ->
                if (parent != null && parent.getCurrentGroupFragment() === this) parent.syncLatencyQueue()
                if (idle) adapter?.scheduleLatencyOrder()
            }
            ProfileManager.addListener(adapter!!)
            GroupManager.addListener(adapter!!)
            configurationListView.adapter = adapter
            configurationListView.setItemViewCacheSize(20)
            val active = parent?.takeIf { cold || it.getCurrentGroupFragment()?.adapter === adapter }
            adapter?.filter(active?.searchQueryText.orEmpty(),
                active?.searchAcrossGroups == true)

            if (!select) {
                val cards = checkNotNull(adapter)
                val animator = NodeCardAnimator()
                list.itemAnimator = animator
                list.suppressDragOnDown = { parent?.globalSearchOpen == true }
                val drag = NodeCardDragCallback(list as ConfigurationNodeList, animator,
                    canStart = { holder -> isEnabled && (holder as? ConfigurationHolder)?.isWaiting == false &&
                        holder.bindingAdapter === cards && cards.canReorder() && parent?.searchQueryText.isNullOrBlank() },
                    start = cards::beginMove, move = cards::move, finish = cards::finishMove,
                    scroll = GroupDragScroll::pixels)
                cardDrag = drag
                cardTouchHelper = ItemTouchHelper(drag).also { it.attachToRecyclerView(list) }
            }

        }

        private fun applyBottomPadding(insets: WindowInsetsCompat?) {
            val clearance = if (activity is MainActivity && !select && !isDuplicateBrowse) {
                resources.getDimensionPixelSize(R.dimen.vpn_bar_scroll_clearance)
            } else 0
            configurationListView.updatePadding(bottom = clearance +
                (insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0))
        }

        internal fun onDuplicateBrowseScopeChanged() {
            if (view == null || !::configurationListView.isInitialized) return
            cancelCardDrag()
            applyBottomPadding(ViewCompat.getRootWindowInsets(configurationListView))
            adapter?.resetBrowseScope()
        }

        private fun cancelCardDrag() {
            cardDrag?.cancelGesture()
            adapter?.finishMove(cancelled = true)
        }

        internal fun refreshStagedNodeDeletion() {
            if (view == null) return
            cancelCardDrag()
            adapter?.refreshStagedNodeDeletion()
        }

        override fun onDestroyView() {
            cancelCardDrag()
            cardTouchHelper?.attachToRecyclerView(null)
            cardTouchHelper = null
            cardDrag = null
            if (::configurationListView.isInitialized) (configurationListView as ConfigurationNodeList).apply {
                finishLayoutChange()
                onLatencyIdleChanged = null
                suppressDragOnDown = null
            }
            adapter?.cancelSearch()
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }
            (parentFragment as? ConfigurationFragment)?.let { host ->
                if (host.view != null && ::proxyGroup.isInitialized && host.adapter.groupFragments[proxyGroup.id] === this) {
                    host.adapter.groupFragments.remove(proxyGroup.id)
                }
            }
            if (::configurationListView.isInitialized) configurationListView.adapter = null
            adapter = null
            super.onDestroyView()
        }

        override fun onDestroy() {
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }

            super.onDestroy()

        }

        private object AddressPayload

        inner class ConfigurationAdapter(private var coldStart: Boolean) : RecyclerView.Adapter<ConfigurationHolder>(),
            ProfileManager.Listener,
            GroupManager.Listener {

            init {
                setHasStableIds(true)
            }

            var configurationIdList: MutableList<Long> = mutableListOf()
            val configurationList = object : LinkedHashMap<Long, ProxyEntity>(256, .75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ProxyEntity>?) = size > 256
            }
            private val pendingLoads = mutableMapOf<Int, Job>()
            private val boundPageSize = GroupCardLoading.BATCH_SIZE
            private val coldTail = if (coldStart) CompletableDeferred<Unit>() else null
            private var cardRevision = 0L
            private var latencyOrderPending = false
            // RecyclerView can retain detached holders after their row leaves the LRU.
            private val boundHolders = java.util.WeakHashMap<ConfigurationHolder, Unit>()

            internal fun refreshNodeSelection(selection: NodeCardSelection) {
                boundHolders.keys.forEach { holder ->
                    if (!holder.isWaiting) holder.bindSelection(selection)
                }
            }

            internal fun acceptSavedLatency(groupId: Long, saved: Map<Long, LatencyMeasurement>) {
                val query = searchGeneration.currentQuery
                if (proxyGroup.id != groupId && query?.isGlobal != true) return
                cardRevision++
                fun merge(row: ProxyEntity) {
                    val value = saved[row.id] ?: return
                    row.status = value.status
                    row.ping = value.ping
                    row.error = value.error
                }
                configurationList.values.forEach(::merge)
                boundHolders.keys.forEach { if (!it.isWaiting) merge(it.entity) }
                scheduleOrderAfterLatencyChange()
            }

            internal fun clearLatency(groupId: Long) {
                if (!includesGroup(groupId)) return
                cardRevision++
                fun clear(row: ProxyEntity) {
                    row.status = 0
                    row.ping = 0
                    row.error = null
                }
                configurationList.values.forEach { if (it.groupId == groupId) clear(it) }
                boundHolders.keys.forEach { holder ->
                    if (!holder.isWaiting && holder.entity.groupId == groupId) {
                        clear(holder.entity)
                        holder.refreshLatency()
                    }
                }
                scheduleOrderAfterLatencyChange()
            }

            override suspend fun onTrafficCleared(groupId: Long) {
                onMainDispatcher {
                    if (view == null || adapter !== this@ConfigurationAdapter || !includesGroup(groupId)) return@onMainDispatcher
                    cardRevision++
                    fun clear(row: ProxyEntity) {
                        row.tx = 0
                        row.rx = 0
                    }
                    configurationList.values.forEach { if (it.groupId == groupId) clear(it) }
                    boundHolders.keys.forEach { holder ->
                        if (!holder.isWaiting && holder.entity.groupId == groupId) {
                            clear(holder.entity)
                            holder.bindTraffic(holder.entity)
                        }
                    }
                }
            }

            private fun scheduleOrderAfterLatencyChange() {
                if (DataStore.hideFailedNodeCards || (optimisticOrder ?: proxyGroup.order) == GroupOrder.BY_DELAY) {
                    latencyOrderPending = true
                    scheduleLatencyOrder()
                }
            }

            private fun latencyListIsIdle(): Boolean =
                (parentFragment as? ConfigurationFragment)?.latencyMenuTransitionRunning != true &&
                    !configurationListView.isComputingLayout &&
                    (configurationListView as ConfigurationNodeList).canAnimateLatencyCards()

            private var latencyOrderJob: Job? = null

            fun scheduleLatencyOrder() {
                if (!latencyOrderPending || latencyOrderJob?.isActive == true) return
                val owner = viewLifecycleOwnerLiveData.value ?: return
                // Idle listeners can run inside RecyclerView's own callbacks. Cross a frame
                // boundary, then recheck the adapter and wait out any layout in progress.
                latencyOrderJob = owner.lifecycleScope.launch {
                    do { awaitFrame() } while (configurationListView.isComputingLayout)
                    if (viewLifecycleOwnerLiveData.value !== owner || adapter !== this@ConfigurationAdapter ||
                        !latencyOrderPending || !latencyListIsIdle() || beforeMove != null
                    ) return@launch
                    val query = searchGeneration.currentQuery ?: return@launch
                    latencyOrderPending = false
                    filter(query.text, query.isGlobal, latencyRefresh = true)
                }
            }

            fun releaseColdTail() { coldTail?.complete(Unit) }

            private fun pageQuery(name: String, global: Boolean) =
                ProfileSearchQuery(name, proxyGroup.id, global && name.isNotBlank())

            fun refreshStagedNodeDeletion() {
                val query = searchGeneration.currentQuery ?: return
                filter(query.text, query.isGlobal, membershipChanged = true)
            }

            fun isPageReady(name: String, global: Boolean, advanceColdTailIfBlocked: Boolean = false): Boolean {
                val list = configurationListView
                if (appliedSearch?.query != pageQuery(name, global) || !hasCurrentSearchResult() ||
                    !list.isAttachedToWindow || !list.isLaidOut || list.isLayoutRequested ||
                    list.isComputingLayout || list.hasPendingAdapterUpdates()
                ) return false
                if (itemCount == 0) return true
                // A restored anchor can straddle two hydration batches. Do not lift the cover
                // when only the first holder is bound and a later visible card is still waiting.
                val first = layoutManager.findFirstVisibleItemPosition()
                val last = layoutManager.findLastVisibleItemPosition()
                val drawable = first != RecyclerView.NO_POSITION && last in first until itemCount &&
                    (first..last).all { position ->
                        // LayoutManager excludes hidden outgoing holders. Reattaching a cached
                        // card can clear isLaidOut while keeping valid bounds and its binding.
                        val card = layoutManager.findViewByPosition(position) ?: return@all false
                        val holder = list.getChildViewHolder(card) as? ConfigurationHolder ?: return@all false
                        val id = configurationIdList[position]
                        !holder.isWaiting && holder.bindingAdapter === this &&
                            holder.bindingAdapterPosition == position && holder.itemId == id && holder.entity.id == id &&
                            card.parent === list && card.isAttachedToWindow && card.visibility == View.VISIBLE &&
                            card.width > 0 && card.height > 0 && !card.isLayoutRequested
                    }
                // The first batch has already laid out; if it cannot serve the visible
                // window, let the next batch advance without claiming this frame is ready.
                if (!drawable && advanceColdTailIfBlocked && coldStart) releaseColdTail()
                return drawable
            }

            internal fun drawGateStatus(name: String, global: Boolean): String {
                val list = configurationListView
                val first = layoutManager.findFirstVisibleItemPosition()
                val last = layoutManager.findLastVisibleItemPosition()
                val visible = if (first >= 0 && last in first until itemCount) (first..last).map { position ->
                    val holder = list.findViewHolderForAdapterPosition(position) as? ConfigurationHolder
                    "${holder?.isWaiting}/${holder?.itemView?.isLaidOut}/${holder?.itemView?.isLayoutRequested}"
                } else emptyList()
                return "rows=$itemCount applied=${appliedSearch?.query == pageQuery(name, global)} " +
                    "current=${hasCurrentSearchResult()} loading=${searchLoading?.isActive} " +
                    "attached=${list.isAttachedToWindow} laidOut=${list.isLaidOut} " +
                    "layoutRequested=${list.isLayoutRequested} pending=${list.hasPendingAdapterUpdates()} " +
                    "visible=$first..$last holders=$visible"
            }

            fun ensureLoaded(name: String, global: Boolean) {
                val query = pageQuery(name, global)
                if (query != searchGeneration.currentQuery ||
                    (!hasCurrentSearchResult() && searchLoading?.isActive != true)) filter(name, global)
            }

            private fun loadCards(position: Int) {
                val start = position / boundPageSize * boundPageSize
                val end = minOf(start + boundPageSize, configurationIdList.size)
                if (position !in configurationIdList.indices || start in pendingLoads) return
                val pageIds = configurationIdList.subList(start, end).toList()
                if (pageIds.all { it in configurationList }) return
                val owner = viewLifecycleOwnerLiveData.value ?: return
                pendingLoads[start] = owner.lifecycleScope.launch {
                    try {
                        var revision: Long
                        var rows: List<ProxyEntity>
                        do {
                            revision = cardRevision
                            rows = withContext(Dispatchers.IO) {
                                traceLatency("NekoPro.cards.loadPage") { ProfileManager.getProfiles(pageIds) }
                            }
                        } while (revision != cardRevision)
                        if (isDuplicateBrowse && rows.any { !includesGroup(it.groupId) }) {
                            reloadProfiles()
                            return@launch
                        }
                        if (end > configurationIdList.size || configurationIdList.subList(start, end) != pageIds) return@launch
                        for (row in rows) if (row.id !in configurationList) configurationList[row.id] = row
                        // Walk the attached holders once. Looking up each of the 30 adapter
                        // positions scans the children even for offscreen prefetch pages.
                        for (childIndex in 0 until configurationListView.childCount) {
                            val holder = configurationListView.getChildViewHolder(configurationListView.getChildAt(childIndex))
                                as? ConfigurationHolder ?: continue
                            val index = holder.bindingAdapterPosition
                            if (holder.isWaiting && holder.bindingAdapter === this@ConfigurationAdapter &&
                                index in start until end && holder.itemId == configurationIdList[index] &&
                                holder.itemId in configurationList
                            ) notifyItemChanged(index)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                    } finally {
                        if (pendingLoads[start] === coroutineContext[Job]) pendingLoads.remove(start)
                    }
                }
            }

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): ConfigurationHolder {
                return ConfigurationHolder(
                    LayoutInflater.from(parent.context)
                        .inflate(R.layout.layout_profile, parent, false)
                )
            }

            override fun getItemId(position: Int): Long {
                return configurationIdList[position]
            }

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int) {
                boundHolders[holder] = Unit
                val item = holder.itemView
                val margins = item.layoutParams as RecyclerView.LayoutParams
                val verticalMargin = item.resources.getDimensionPixelSize(
                    // Keep the grid row gap identical to the single-column card gap.
                    // layout_profile.xml still supplies the shared horizontal inset.
                    R.dimen.rule_card_vertical_margin,
                )
                if (margins.topMargin != verticalMargin || margins.bottomMargin != verticalMargin) {
                    margins.topMargin = verticalMargin
                    margins.bottomMargin = verticalMargin
                    item.layoutParams = margins
                }
                val row = configurationList[configurationIdList[position]]
                if (row == null) {
                    holder.waitForProfile()
                    loadCards(position)
                } else holder.bind(row)
                if (position % boundPageSize >= boundPageSize - 8) loadCards(position + 8)
                if (position % boundPageSize < 8 && position >= boundPageSize) loadCards(position - 8)
            }

            private var addressSetting = DataStore.alwaysShowAddress && !DataStore.hideNodeAddress

            fun refreshAddresses(animate: Boolean, force: Boolean) {
                val next = DataStore.alwaysShowAddress && !DataStore.hideNodeAddress
                if (!force && next == addressSetting) return
                addressSetting = next
                // Animate attached rows only. The payload also invalidates cached holders.
                for (index in 0 until configurationListView.childCount) {
                    val holder = configurationListView.getChildViewHolder(configurationListView.getChildAt(index))
                    if (holder is ConfigurationHolder && holder.bindingAdapter === this) holder.bindAddress(animate)
                }
                if (!force && itemCount > 0) notifyItemRangeChanged(0, itemCount, AddressPayload)
            }

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int, payloads: MutableList<Any>) {
                if (payloads.isNotEmpty() && payloads.all { it === AddressPayload } && !holder.isWaiting &&
                    holder.entity.id == getItemId(position)) {
                    holder.bindAddress(animate = false, keepMotion = true)
                    holder.bindSelection()
                } else super.onBindViewHolder(holder, position, payloads)
            }

            override fun onViewAttachedToWindow(holder: ConfigurationHolder) {
                // A waiting holder can leave the viewport before its page returns. If
                // RecyclerView kept it in the cache, attaching it may skip onBind.
                val index = holder.bindingAdapterPosition
                if (holder.isWaiting && configurationIdList.getOrNull(index) == holder.itemId) {
                    val row = configurationList[holder.itemId]
                    if (row != null) holder.bind(row) else loadCards(index)
                } else if (!holder.isWaiting) {
                    // A cached holder can miss live updates while detached, then attach without a bind.
                    val row = configurationList[holder.itemId] ?: holder.entity
                    holder.entity.tx = row.tx
                    holder.entity.rx = row.rx
                    holder.bindTraffic(holder.entity, animate = false)
                    holder.bindSelection()
                }
                holder.attachLatency()
                holder.refreshResultGesture()
            }

            override fun onViewDetachedFromWindow(holder: ConfigurationHolder) {
                holder.clearResultGesture()
                holder.detachLatency()
            }

            override fun onViewRecycled(holder: ConfigurationHolder) {
                boundHolders.remove(holder)
                holder.detachLatency()
                holder.waitForProfile()
            }

            override fun getItemCount(): Int {
                return configurationIdList.size
            }

            private var beforeMove: List<Long>? = null
            private var dragId: Long? = null
            private var moveOrder = GroupOrder.ORIGIN
            private var deferredFilter: ProfileSearchQuery? = null
            private var deferredMembershipChange = false
            private var optimisticOrder: Int? = null

            private val searchGeneration = ProfileSearchGeneration()
            private var searchLoading: Job? = null
            private var appliedSearch: ProfileSearchGeneration.Request? = null
            private var membershipReloadPending = false
            private var hasCustomFilter = false
            private var dragUsesLocalOrder = false
            fun exportMatches(id: Long, text: String, global: Boolean): LongArray? {
                val query = pageQuery(text, global)
                if (!hasCurrentSearchResult() || appliedSearch?.query != query) return null
                if (!query.isGlobal && id != query.groupId) return LongArray(0)
                return configurationIdList.toLongArray()
            }
            val awaitingColdRows: Boolean get() = coldStart
            fun hasCurrentUnfilteredResult() = hasCurrentSearchResult() && appliedSearch?.query == pageQuery("", false)
            internal fun resultGestureRequest(host: ConfigurationFragment): ProfileSearchGeneration.Request? =
                appliedSearch?.takeIf { host.globalSearchOpen && searchGeneration.accepts(it) &&
                    it.query == pageQuery(host.searchQueryText, global = true) }

            internal fun refreshResultGestures() {
                for (i in 0 until configurationListView.childCount) {
                    val holder = configurationListView.getChildViewHolder(configurationListView.getChildAt(i))
                    (holder as? ConfigurationHolder)?.refreshResultGesture()
                }
            }

            fun hasCurrentSearchResult(): Boolean = appliedSearch?.let { searchGeneration.accepts(it) } == true
            fun cancelSearch() {
                searchLoading?.cancel()
                pendingLoads.values.toList().forEach { it.cancel() }
                pendingLoads.clear()
                searchGeneration.invalidate()
                appliedSearch = null
            }
            fun resetBrowseScope() {
                cancelSearch()
                configurationIdList.clear()
                configurationList.clear()
                membershipReloadPending = false
                notifyDataSetChanged()
                reloadProfiles()
            }

            fun filter(name: String, global: Boolean = false, membershipChanged: Boolean = false,
                       latencyRefresh: Boolean = false) {
                val query = pageQuery(name, global)
                val clusterIds = (parentFragment as? ConfigurationFragment)?.takeIf { it.isBrowsingDuplicates }
                    ?.duplicateGroupIds
                val allowedIds = clusterIds?.toHashSet()
                // A previous Configuration child can still be attached while its page is being removed.
                if (allowedIds != null && query.groupId !in allowedIds) return
                val revisionAtStart = cardRevision
                if (beforeMove != null) {
                    deferredFilter = query
                    deferredMembershipChange = membershipChanged
                    return
                }
                val base = configurationIdList.takeIf {
                    membershipChanged && !coldStart && appliedSearch?.query == query &&
                        (hasCurrentSearchResult() || membershipReloadPending) &&
                        configurationListView.canAnimateContent() && configurationListView.itemAnimator is NodeCardAnimator
                }
                // If a latency-only refresh leaves the IDs in place, retain the cache,
                // holder bindings and page loads.
                val retainLatencyIds = latencyRefresh && !coldStart && !membershipReloadPending && appliedSearch?.query == query
                val oldIds = base?.toList()
                val request = searchGeneration.begin(query)
                val staged = coldStart && name.isBlank()
                membershipReloadPending = base != null
                if (!membershipReloadPending && !retainLatencyIds) appliedSearch = null
                searchLoading?.cancel()
                val owner = viewLifecycleOwnerLiveData.value ?: return
                val templateContext = requireContext().applicationContext
                val hidden = (parentFragment as? ConfigurationFragment)?.pendingNodeDeletion?.hiddenIds.orEmpty()
                val previous = NodeCardOrderStore.pendingWrite
                searchLoading = owner.lifecycleScope.launch(Dispatchers.IO + CoroutineExceptionHandler { _, error -> Logs.w(error) }) {
                    previous?.join()
                    val localOrder = SagerDatabase.groupDao.getOrder(query.groupId) ?: return@launch
                    val globalOrder = templateGroups.orderOverride()
                    val order = templateGroups.order(localOrder, globalOrder)
                    val dao = SagerDatabase.proxyDao
                    val ids = when {
                        query.isGlobal && clusterIds != null -> clusterIds.flatMap(dao::getIdsByGroup)
                        query.isGlobal -> dao.getAllIds()
                        order == GroupOrder.BY_DELAY -> dao.getIdsByGroupByDelay(query.groupId)
                        // Original order reads the stored group ranks, not the name/delay projection.
                        else -> dao.getIdsByGroup(query.groupId)
                    }
                    val hideAddress = DataStore.hideNodeAddress
                    val hideFailed = DataStore.hideFailedNodeCards
                    val filters = templateGroups.filters()
                    val customFilterEnabled = if (query.isGlobal) filters.anyEnabled() else filters.enabled(query.groupId)
                    val blocked = NodeFilterPolicy.activeKeywords(customFilterEnabled) {
                        nodeFilterKeywords(templateContext)
                    }
                    val liveIds = if (hidden.isEmpty()) ids else ids.filterNot { it in hidden }
                    val matches = query.text.takeIf(String::isNotBlank)?.let(NodeNameSearch::compile)
                    val customKey = if (order == GroupOrder.CUSTOM) {
                        try {
                            BuiltInTemplates.ordering(templateContext)
                        } catch (e: BuiltInTemplates.TemplateException) {
                            onMainDispatcher {
                                if (view?.isShown == true && searchGeneration.accepts(request)) {
                                    (parentFragment as? ConfigurationFragment)?.snackbar(e.localizedMessage(templateContext))?.show()
                                }
                            }
                            null
                        }
                    } else null
                    val groupsById = SagerDatabase.groupDao.allGroups().associateBy { it.id }
                    val groupFilters = groupsById.mapValues { (_, group) ->
                        group.nodeFilter(if (group.type == GroupType.SUBSCRIPTION) GroupNodeFilterScope.SUBSCRIPTION else GroupNodeFilterScope.CONFIGURATION)
                    }
                    val groupMatchers = groupFilters.mapValues { (_, filter) ->
                        if (filter.isEnabled()) runCatching { filter.matcher() }.getOrNull() else null
                    }
                    val groupFilterEnabled = if (query.isGlobal) groupMatchers.values.any { it != null }
                        else groupMatchers[query.groupId] != null
                    val ordered = if (matches == null && blocked.isEmpty() && !hideFailed && !groupFilterEnabled &&
                        order != GroupOrder.BY_NAME && customKey == null) liveIds else {
                        val labels = ArrayList<Pair<Long, String>>()
                        val customLabels = ArrayList<Pair<Long, BuiltInTemplates.SortKey>>()
                        for (page in liveIds.chunked(128)) {
                            ensureActive()
                            val rows = dao.getEntities(page).associateBy { it.id }
                            for (id in page) {
                                val row = rows[id] ?: continue
                                if (allowedIds != null && row.groupId !in allowedIds) continue
                                if (hideFailed && NodeNameSearch.isFailed(row.status)) continue
                                if (blocked.isNotEmpty() && filters.enabled(row.groupId) &&
                                    NodeNameSearch.hidden(row.displayName(), blocked)) continue
                                val groupMatcher = groupMatchers[row.groupId]
                                if (groupMatcher != null && !groupMatcher(row.displayName())) continue
                                if (matches != null) {
                                    val fields = if (hideAddress) listOf(
                                        AddressRedactor.beanTitle(row.requireBean(), true), row.displayType(),
                                    ) else listOf(row.displayName(), row.displayType(), row.displayAddress())
                                    if (!matches(fields)) continue
                                }
                                if (customKey != null) {
                                    customLabels.add(id to customKey(row.displayName(), row.displayType()))
                                    continue
                                }
                                val key = when (order) {
                                    GroupOrder.BY_NAME -> row.displayName()
                                    GroupOrder.BY_DELAY -> if (query.isGlobal) (if (row.status == 1) row.ping else Int.MAX_VALUE)
                                        .toString().padStart(11, '0') else ""
                                    else -> ""
                                }
                                labels.add(id to key)
                            }
                        }
                        if (order == GroupOrder.BY_NAME || (order == GroupOrder.BY_DELAY && query.isGlobal)) {
                            labels.sortBy { it.second }
                        }
                        if (customKey == null) labels.map { it.first }
                        else BuiltInTemplates.orderedIds(customLabels)
                    }
                    val changes = oldIds?.let { NodeMembershipChanges.between(it, ordered) }
                    var start = 0
                    for (stage in GroupCardLoading.plan(ordered.size, staged)) {
                        ensureActive()
                        // Only a bounded front window is hydrated; the final update exposes
                        // every sorted ID, not thousands of eagerly deserialized entities.
                        val rows = if (stage.hydrateThrough > start)
                            dao.getEntities(ordered.subList(start, stage.hydrateThrough)) else emptyList()
                        val additions = ordered.subList(start, stage.visibleThrough)
                        val accepted = onMainDispatcher {
                            if (!isAdded || view == null || adapter !== this@ConfigurationAdapter ||
                                !searchGeneration.accepts(request) || hideAddress != DataStore.hideNodeAddress ||
                                hideFailed != DataStore.hideFailedNodeCards ||
                                globalOrder != templateGroups.orderOverride() || filters != templateGroups.filters()
                            ) return@onMainDispatcher false
                            // An imported/moved row can change ownership between the ID and entity reads.
                            if (allowedIds != null && rows.any { it.groupId !in allowedIds }) {
                                filter(name, global, membershipChanged)
                                return@onMainDispatcher false
                            }
                            if (latencyRefresh && !latencyListIsIdle()) {
                                latencyOrderPending = true
                                scheduleLatencyOrder()
                                return@onMainDispatcher false
                            }
                            if (revisionAtStart != cardRevision) {
                                // Cold loading has multiple stages. Even a later stage can carry
                                // stale rows (or stale sorted IDs) across a latency transaction.
                                if (latencyRefresh) {
                                    latencyOrderPending = true
                                    scheduleLatencyOrder()
                                } else filter(name, global, membershipChanged)
                                return@onMainDispatcher false
                            }
                            // Never commit a presentation-only override to a group's ranks/order.
                            dragUsesLocalOrder = globalOrder != true && order == localOrder
                            if (retainLatencyIds && optimisticOrder == order &&
                                hasCustomFilter == blocked.isNotEmpty() && configurationIdList == ordered
                            ) {
                                appliedSearch = request
                                (parentFragment as? ConfigurationFragment)?.onSearchResultsChanged(this@ConfigurationAdapter)
                                return@onMainDispatcher false
                            }
                            val membership = changes?.takeIf { start == 0 && base === configurationIdList &&
                                optimisticOrder == order }
                            if (start == 0) {
                                optimisticOrder = order
                                hasCustomFilter = blocked.isNotEmpty()
                                pendingLoads.values.toList().forEach { it.cancel() }
                                pendingLoads.clear()
                                if (membership == null) configurationList.clear()
                                else for (range in membership.removals) {
                                    for (index in range) configurationList.remove(configurationIdList[index])
                                }
                                configurationIdList = additions.toMutableList()
                            } else {
                                configurationIdList.addAll(additions)
                            }
                            for (row in rows) if (row.id !in configurationList) configurationList[row.id] = row
                            appliedSearch = request
                            membershipReloadPending = false
                            if (membership != null) {
                                membership.removals.asReversed().forEach { notifyItemRangeRemoved(it.first, it.count()) }
                                membership.insertions.forEach { notifyItemRangeInserted(it.first, it.count()) }
                                // A retained waiting card may have had its old page load cancelled above.
                                // Rebind only those attached survivors; insertions bind on their own.
                                for (childIndex in 0 until configurationListView.childCount) {
                                    val holder = configurationListView.getChildViewHolder(configurationListView.getChildAt(childIndex))
                                        as? ConfigurationHolder ?: continue
                                    val position = holder.bindingAdapterPosition
                                    if (holder.isWaiting && configurationIdList.getOrNull(position) == holder.itemId) {
                                        notifyItemChanged(position)
                                    }
                                }
                            } else if (start == 0) notifyDataSetChanged()
                            else notifyItemRangeInserted(start, additions.size)
                            if (stage.visibleThrough == ordered.size) {
                                coldStart = false
                                (parentFragment as? ConfigurationFragment)?.onSearchResultsChanged(this@ConfigurationAdapter)
                            }
                            true
                        }
                        if (!accepted) return@launch
                        start = stage.visibleThrough
                        if (start < ordered.size) {
                            // Don't queue tail layout ahead of the first transition frame.
                            coldTail?.await()
                            awaitFrame()
                        }
                    }
                }
            }

            fun canReorder(): Boolean = !coldStart && !isDuplicateBrowse &&
                (parentFragment as? ConfigurationFragment)?.pendingNodeDeletion?.hasHiddenIds() != true &&
                !configurationListView.hasPendingAdapterUpdates() && hasCurrentSearchResult() &&
                searchGeneration.currentQuery?.text?.isBlank() == true && dragUsesLocalOrder && NodeCardOrder.canDrag(optimisticOrder ?: proxyGroup.order)

            fun beginMove() {
                beforeMove = configurationIdList.toList()
                dragId = null
                moveOrder = optimisticOrder ?: proxyGroup.order
            }

            fun move(from: Int, to: Int): Boolean {
                if (beforeMove == null) return false
                val lifted = configurationIdList.getOrNull(from) ?: return false
                if (dragId != null && dragId != lifted) return false
                if (!NodeCardOrder.move(configurationIdList, from, to)) return false
                dragId = lifted
                notifyItemMoved(from, to)
                return true
            }

            fun finishMove(cancelled: Boolean) {
                val before = beforeMove ?: return
                val lifted = dragId
                beforeMove = null
                dragId = null
                if (configurationIdList != before) {
                    if (cancelled) {
                        // Reverse the lifted ID's move without a full adapter invalidation.
                        if (lifted != null) {
                            val from = configurationIdList.indexOf(lifted)
                            val to = before.indexOf(lifted)
                            if (NodeCardOrder.move(configurationIdList, from, to)) notifyItemMoved(from, to)
                        }
                    } else {
                        optimisticOrder = NodeCardOrder.afterDrag(moveOrder)
                        NodeCardOrderStore.save(proxyGroup.id, moveOrder, configurationIdList.toList(),
                            preserveHiddenSlots = hasCustomFilter || DataStore.hideFailedNodeCards, onFailure = ::reloadProfiles)
                    }
                }
                deferredFilter?.let {
                    deferredFilter = null
                    val membership = deferredMembershipChange
                    deferredMembershipChange = false
                    filter(it.text, it.isGlobal, membership)
                } ?: scheduleLatencyOrder()
            }

            private fun includesGroup(groupId: Long): Boolean {
                if (searchGeneration.currentQuery?.isGlobal != true) return groupId == proxyGroup.id
                val host = parentFragment as? ConfigurationFragment
                return host?.isBrowsingDuplicates != true || groupId in host.duplicateGroupIds
            }

            override suspend fun onAdd(profile: ProxyEntity) {
                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter || profile.id in configurationIdList) return@post
                    if (profile.id in (parentFragment as? ConfigurationFragment)?.pendingNodeDeletion?.hiddenIds.orEmpty()) return@post
                    if (!includesGroup(profile.groupId)) return@post
                    if (hasCustomFilter || DataStore.hideFailedNodeCards || beforeMove != null || !hasCurrentSearchResult() || coldStart || searchGeneration.currentQuery?.text?.isNotBlank() == true ||
                        (optimisticOrder ?: proxyGroup.order) != GroupOrder.ORIGIN) {
                        reloadProfiles()
                        return@post
                    }
                    val pos = itemCount
                    configurationList[profile.id] = profile
                    configurationIdList.add(profile.id)
                    notifyItemInserted(pos)
                }
            }

            override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) {
                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter) return@post
                    if (!includesGroup(profile.groupId)) return@post
                    if (hasCustomFilter || DataStore.hideFailedNodeCards || !hasCurrentSearchResult() || coldStart || searchGeneration.currentQuery?.text?.isNotBlank() == true) {
                        reloadProfiles()
                        return@post
                    }
                    val index = configurationIdList.indexOf(profile.id)
                    if (index < 0) return@post
                    val oldProfile = configurationList[profile.id]
                    if (optimisticOrder == GroupOrder.CUSTOM &&
                        (oldProfile == null || oldProfile.displayName() != profile.displayName() ||
                            oldProfile.displayType() != profile.displayType())) {
                        reloadProfiles()
                        return@post
                    }
                    // WHY: Preserve live rx/tx counters directly on the new entity before binding
                    // instead of scheduling a second TrafficData callback that could re-bind a
                    // recycled or not-yet-swapped holder.entity with stale fields.
                    if (noTraffic && oldProfile != null) {
                        profile.rx = oldProfile.rx
                        profile.tx = oldProfile.tx
                    }
                    configurationList[profile.id] = profile
                    val holder = layoutManager.findViewByPosition(index)
                        ?.let { configurationListView.getChildViewHolder(it) } as? ConfigurationHolder
                    if (holder != null && !holder.isWaiting && holder.entity.id == profile.id) {
                        holder.bind(profile)
                    } else {
                        notifyItemChanged(index)
                    }
                }
            }

            override suspend fun onTrafficBatch(rows: Map<Long, TrafficData>) {
                onMainDispatcher {
                    if (view == null || adapter !== this@ConfigurationAdapter) return@onMainDispatcher
                    // A holder may share the cached entity or survive that entity's eviction.
                    // Update it first so a cached write cannot mask a real label change.
                    boundHolders.keys.forEach { holder ->
                        if (!holder.isWaiting) rows[holder.entity.id]?.let { data ->
                            if (holder.entity.rx != data.rx || holder.entity.tx != data.tx) {
                                holder.entity.rx = data.rx
                                holder.entity.tx = data.tx
                                holder.bindTraffic(holder.entity)
                            }
                        }
                    }
                    rows.forEach { (id, data) ->
                        configurationList[id]?.let { row ->
                            row.rx = data.rx
                            row.tx = data.tx
                        }
                    }
                }
            }

            override suspend fun onUpdated(data: TrafficData) = onTrafficBatch(mapOf(data.id to data))

            override suspend fun onRemoved(groupId: Long, profileId: Long) {
                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter) return@post
                    if (!includesGroup(groupId)) return@post
                    if (beforeMove != null || !hasCurrentSearchResult() || coldStart) {
                        reloadProfiles()
                        return@post
                    }
                    val index = configurationIdList.indexOf(profileId)
                    if (index < 0) return@post
                    configurationIdList.removeAt(index)
                    configurationList.remove(profileId)
                    notifyItemRemoved(index)
                }
            }

            override suspend fun groupAdd(group: ProxyGroup) = Unit
            override suspend fun groupRemoved(groupId: Long) = Unit

            override suspend fun groupUpdated(group: ProxyGroup) {
                if (group.id != proxyGroup.id) return
                proxyGroup = group
                reloadProfiles()
            }

            override suspend fun groupUpdated(groupId: Long) {
                if (groupId == proxyGroup.id) {
                    proxyGroup = SagerDatabase.groupDao.getById(groupId) ?: return
                } else if (!includesGroup(groupId)) return
                reloadProfiles()
            }

            override suspend fun groupMembershipChanged(groupId: Long) {
                if (includesGroup(groupId)) {
                    reloadProfiles(membershipChanged = true)
                }
            }

            fun reloadProfiles() = reloadProfiles(membershipChanged = false)

            private fun reloadProfiles(membershipChanged: Boolean) {
                val host = parentFragment as? ConfigurationFragment
                configurationListView.post {
                    if (view == null || adapter !== this@ConfigurationAdapter) return@post
                    val active = host?.takeIf {
                        it.coldPageId == proxyGroup.id || it.getCurrentGroupFragment()?.adapter === this
                    }
                    filter(active?.searchQueryText.orEmpty(), active?.searchAcrossGroups == true,
                        membershipChanged = membershipChanged)
                }
            }

        }

        fun deleteNodes(ids: List<Long>, global: Boolean = false, groupId: Long = proxyGroup.id) {
            if (isDuplicateBrowse) return
            val host = parentFragment as? ConfigurationFragment ?: return
            host.viewLifecycleOwner.lifecycleScope.launch {
                try {
                    host.stageNodeDeletion(ids, groupId.takeUnless { global })
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    host.snackbar(R.string.configuration_cleanup_changed).show()
                }
            }
        }

        val profileAccess = Mutex()
        val reloadAccess = Mutex()
        // If the binder disappears *during* the database write, a later explicit tap
        // may finish that selection. Never replay a reload on reconnect by itself.
        private var unsentSelection: Long? = null

        inner class ConfigurationHolder(val view: View) : RecyclerView.ViewHolder(view) {

            lateinit var entity: ProxyEntity
            var isWaiting = true
                private set

            private var resultPress: QuickLongPress? = null
            private var pressRequest: ProfileSearchGeneration.Request? = null

            private fun consumeResultTouch() {
                if (resultPress?.hasActiveTouch == true) {
                    (configurationListView as ConfigurationNodeList).consumeGlobalResultTouch()
                }
            }

            fun clearResultGesture() {
                consumeResultTouch() // A changed binding must not inherit the old DOWN.
                resultPress?.unbind()
                resultPress = null
                pressRequest = null
            }

            fun refreshResultGesture() {
                val host = parentFragment as? ConfigurationFragment
                val cards = adapter
                val request = if (host != null && !isWaiting && bindingAdapter === cards &&
                    view.isAttachedToWindow) cards?.resultGestureRequest(host) else null
                if (pressRequest === request) return
                clearResultGesture()
                if (request == null || host == null || cards == null) return
                pressRequest = request
                val id = entity.id
                val group = entity.groupId
                resultPress = QuickLongPress(view) {
                    consumeResultTouch() // Latch before navigation can replace the holder/listener.
                    if (!isWaiting && view.isAttachedToWindow && view.isShown && bindingAdapter === cards &&
                        adapter === cards && host.getCurrentGroupFragment() === this@GroupFragment &&
                        cards.resultGestureRequest(host) === request && cards.configurationIdList.getOrNull(bindingAdapterPosition) == id &&
                        itemId == id && entity.id == id && entity.groupId == group) {
                        host.revealGlobalSearchResult(entity)
                    }
                    true // Even a stale long press must not fall through to select the node.
                }
            }

            fun waitForProfile() {
                clearResultGesture()
                indexLatency(null)
                isWaiting = true
                cardLatency.reset()
                trafficBinding.reset()
                addressMotion.bind(null, animate = false)
                renderedLatency = null
                view.visibility = View.INVISIBLE
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }

            private val card = view as com.google.android.material.card.MaterialCardView
            private val selectedStrokeWidth = resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected)
            val profileName: ProfileNameTextView = view.findViewById(R.id.profile_name)
            val profileType: TextView = view.findViewById(R.id.profile_type)
            private val profileAddress: EndpointTextView = view.findViewById(R.id.profile_address)
            private val addressMotion = NodeAddressMotion(view.findViewById(R.id.address_row), profileAddress)
            private val titleContainer: View = view.findViewById(R.id.title_text_container)
            private val profileStatus: TextView = view.findViewById(R.id.profile_status)
            private val defaultStatusColors = profileStatus.textColors
            private val cardLatency = CardLatencyBinding(profileStatus)
            private var latencyAttached = false
            private var indexedLatencyId: Long? = null
            private var renderedLatency: LatencyMeasurement? = null
            private val trafficBinding = CardTrafficBinding(view.findViewById(R.id.traffic_text))
            private val dualColumnMenu: ImageView = view.findViewById(R.id.double_column_menu)
            val editButton: ImageView = view.findViewById(R.id.edit)
            val shareLayout: LinearLayout = view.findViewById(R.id.share)
            val shareLayer: LinearLayout = view.findViewById(R.id.share_layer)
            val shareButton: ImageView = view.findViewById(R.id.shareIcon)
            val removeButton: ImageView = view.findViewById(R.id.remove)

            fun bind(proxyEntity: ProxyEntity) {
                if (parentFragment !is ConfigurationFragment) return
                val isDualColumn = layoutManager is GridLayoutManager
                val sameCard = !isWaiting && ::entity.isInitialized && entity.id == proxyEntity.id
                if (!sameCard || entity.groupId != proxyEntity.groupId) clearResultGesture()
                if (!sameCard) {
                    cardLatency.reset()
                    trafficBinding.reset()
                    renderedLatency = null
                }
                entity = proxyEntity
                isWaiting = false
                view.visibility = View.VISIBLE
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

                if (isDuplicateBrowse) {
                    view.setOnClickListener(null)
                    view.isClickable = false
                } else if (select) {
                    view.setOnClickListener {
                        (activity as? SelectCallback)?.returnProfile(proxyEntity.id)
                    }
                } else {
                    view.setOnClickListener {
                        if (isDuplicateBrowse) return@setOnClickListener
                        val host = activity as? MainActivity ?: return@setOnClickListener
                        val targetId = proxyEntity.id
                        viewLifecycleOwner.lifecycleScope.launch {
                            profileAccess.withLock {
                                val state = host.nodeCommandState() ?: return@withLock
                                val changed = withContext(Dispatchers.IO) {
                                    if (DataStore.selectedProxy == targetId) false else {
                                        DataStore.selectedProxy = targetId
                                        true
                                    }
                                }
                                if (changed) unsentSelection = targetId.takeIf { state.canStop }
                                if (unsentSelection == targetId) {
                                    if (!state.canStop) unsentSelection = null
                                    else if (reloadAccess.tryLock()) {
                                        try {
                                            if (host.nodeCommandState()?.canStop == true) {
                                                // The service applies the upstream selector policy: hot-switch only
                                                // when the running and target profiles share the active selector;
                                                // otherwise reload() performs a full stop and rebuild.
                                                SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.SelectorOnly(targetId))
                                                unsentSelection = null
                                                Logs.i("vpn-ui command=select")
                                            }
                                        } finally { reloadAccess.unlock() }
                                    }
                                } else if (!changed && SagerNet.isTv) host.toggleVpn()
                            }
                        }
                    }
                }

                profileName.text = proxyEntity.displayName()
                profileName.minLines = 2
                profileName.maxLines = 2
                profileName.twoColumnDisplay = isDualColumn
                profileName.wrapLongNames = !isDualColumn
                titleContainer.setPaddingRelative(
                    titleContainer.paddingStart, 0,
                    resources.getDimensionPixelSize(
                        when {
                            select -> R.dimen.profile_card_no_actions_width
                            isDualColumn -> R.dimen.profile_card_action_width
                            else -> R.dimen.profile_card_actions_width
                        }
                    ), 0
                )
                val firstLineCenter = profileName.paint.fontMetricsInt.run { (bottom - top) / 2 }
                val actionCenter = resources.getDimensionPixelSize(R.dimen.profile_card_action_width) / 2
                profileName.gravity = Gravity.TOP
                profileName.setPadding(0, (actionCenter - firstLineCenter).coerceAtLeast(0), 0, 0)
                val fullProtocol = proxyEntity.displayType()
                profileType.text = io.nekohasekai.sagernet.widget.TwoColumnProtocolLabel.display(fullProtocol, isDualColumn)
                profileType.contentDescription = fullProtocol

                bindTraffic(proxyEntity, animate = sameCard)
                bindAddress(animate = false, keepMotion = sameCard)

                if (latencyAttached) indexLatency(entity.id)
                refreshLatency(force = true, animate = sameCard && latencyAttached)
                bindActions(proxyEntity, isDualColumn)
                refreshResultGesture()
            }

            fun bindAddress(animate: Boolean, keepMotion: Boolean = false) {
                if (isWaiting) return
                val pf = parentFragment as? ConfigurationFragment ?: return
                val hidden = DataStore.hideNodeAddress
                val endpoint = if (pf.alwaysShowAddress && !hidden) entity.displayAddress() else null
                addressMotion.bind(endpoint, animate && !hidden, keepMotion && !hidden)
            }

            fun attachLatency() {
                latencyAttached = true
                if (!isWaiting && ::entity.isInitialized) indexLatency(entity.id)
                refreshLatency(animate = false)
            }

            fun detachLatency() {
                latencyAttached = false
                indexLatency(null)
                trafficBinding.finish()
                addressMotion.finish()
            }

            private fun indexLatency(id: Long?) {
                if (id == indexedLatencyId) return
                val parent = parentFragment as? ConfigurationFragment
                val cards = parent?.attachedLatencyCards
                indexedLatencyId?.let { old ->
                    parent?.cardLatencyRenderQueue?.remove(this)
                    val holders = cards?.get(old)
                    if (holders != null && holders.remove(this) && holders.isEmpty()) cards.remove(old)
                }
                indexedLatencyId = id
                if (id != null) cards?.getOrPut(id) { mutableSetOf() }?.add(this)
            }

            internal fun settleLatencyMotion() = cardLatency.settleMotion()

            internal fun refreshLatency(force: Boolean = false, animate: Boolean = true, deferPending: Boolean = true) {
                if (isWaiting || !::entity.isInitialized || entity.id != itemId) return
                val pf = parentFragment as? ConfigurationFragment ?: return
                val proxyEntity = entity
                val live = pf.cardLatencyResults
                val idle = !pf.latencyMenuTransitionRunning &&
                    (configurationListView as ConfigurationNodeList).canAnimateLatencyCards()
                val canAnimate = animate && latencyAttached && idle
                if (live?.isPending(itemId) == true) {
                    if (pf.latencyMenuTransitionRunning) {
                        if (deferPending && latencyAttached && pf.getCurrentGroupFragment() === this@GroupFragment) {
                            pf.cardLatencyRenderQueue.enqueue(this, animate = false)
                        }
                        if (!force) return
                        val stored = LatencyMeasurement(proxyEntity.id, proxyEntity.status, proxyEntity.ping, proxyEntity.error)
                        renderedLatency = stored
                        cardLatency.showResult(false) { bindLatencyResult(pf, proxyEntity, stored) }
                        return
                    }
                    // A RecyclerView bind may precede its adapter attach callback. The view
                    // already gates its animator on actual window attachment and visibility.
                    cardLatency.showPending(defaultStatusColors.defaultColor, animate = canAnimate, spin = true)
                    return
                }
                val measurement = live?.result(itemId) ?: LatencyMeasurement(
                    proxyEntity.id, proxyEntity.status, proxyEntity.ping, proxyEntity.error,
                )
                val changed = renderedLatency != measurement
                if (!force && !changed && !cardLatency.isPending) return
                if (!changed && !cardLatency.isPending) {
                    // Refresh click handlers for a newly bound entity without replaying the motion.
                    bindLatencyResult(pf, proxyEntity, measurement)
                    return
                }
                val cleared = measurement.status == 0 && (renderedLatency?.status ?: 0) > 0
                renderedLatency = measurement
                if (cleared) {
                    cardLatency.clearResult(canAnimate) { bindLatencyResult(pf, proxyEntity, measurement) }
                    return
                }
                cardLatency.showResult(canAnimate && measurement.status == 1) {
                    bindLatencyResult(pf, proxyEntity, measurement)
                }
            }

            private fun bindLatencyResult(pf: ConfigurationFragment, proxyEntity: ProxyEntity,
                                          measurement: LatencyMeasurement) {
                profileStatus.setOnClickListener(null)
                profileStatus.isClickable = false
                if (measurement.status == 1) {
                    val pingText = getString(R.string.available, measurement.ping)
                    if (!android.text.TextUtils.equals(profileStatus.text, pingText)) profileStatus.text = pingText
                    profileStatus.setTextColor(requireContext().getColour(R.color.surge_green))
                } else if (measurement.status > 1) {
                    profileStatus.setTextColor(requireContext().getColour(R.color.surge_red))
                    val rawError = measurement.error.orEmpty()
                    val label = when (measurement.failure) {
                        LatencyFailure.TIMEOUT -> R.string.connection_test_timeout
                        LatencyFailure.CONNECTION_RESET -> R.string.connection_test_reset
                        else -> R.string.unavailable
                    }
                    val text = getText(label)
                    if (!android.text.TextUtils.equals(profileStatus.text, text)) profileStatus.text = text
                    if (rawError.isNotBlank() && !isDuplicateBrowse) {
                        profileStatus.setOnClickListener {
                            if (isDuplicateBrowse) return@setOnClickListener
                            val ctx = context ?: return@setOnClickListener
                            val sanitizedErr = Protocols.sanitizeErrorMessage(rawError)
                                .let { if (DataStore.hideNodeAddress) AddressRedactor.scrub(it) else it }
                            val isDnsError = rawError.contains("SERVFAIL", ignoreCase = true) ||
                                rawError.contains("NXDOMAIN", ignoreCase = true) ||
                                rawError.contains("lookup ", ignoreCase = true) ||
                                rawError.contains("no such host", ignoreCase = true)
                            val builder = MaterialAlertDialogBuilder(ctx)
                                .setTitle(label)
                                .setMessage(sanitizedErr)
                                .setPositiveButton(android.R.string.ok, null)
                            if (isDnsError) {
                                builder.setNeutralButton(R.string.error_dialog_open_doh_manager) { _, _ ->
                                    pf.openDohManagerFromMainMenu(proxyEntity.groupId)
                                }
                            }
                            builder.show()
                        }
                    }
                } else {
                    if (profileStatus.text.isNotEmpty()) profileStatus.text = ""
                    profileStatus.setTextColor(defaultStatusColors)
                }
            }

            private fun actionAllowed(profile: ProxyEntity, review: ReviewTarget?): Boolean {
                val host = parentFragment as? ConfigurationFragment ?: return false
                return !select && !isWaiting && view.isShown && view.isAttachedToWindow &&
                    bindingAdapter === adapter && bindingAdapterPosition != RecyclerView.NO_POSITION &&
                    entity.id == profile.id && entity.groupId == profile.groupId &&
                    (if (review == null) !host.isBrowsingDuplicates else
                        host.isCurrentReviewTarget(review) && profile.groupId in host.duplicateGroupIds &&
                            host.adapter.containsItem(profile.groupId) && adapter?.hasCurrentSearchResult() == true)
            }

            private fun nodeSelection() = (parentFragment as ConfigurationFragment).currentNodeSelection()

            internal fun bindSelection(selection: NodeCardSelection = (parentFragment as ConfigurationFragment).nodeCardSelection) {
                applySelected(!isDuplicateBrowse && (selectedItem?.id ?: selection.selectedId) == entity.id)
                editButton.isEnabled = selection.canEdit(entity.id)
                removeButton.isEnabled = selection.canDelete(entity.id)
            }

            private fun editNode(profile: ProxyEntity, target: ReviewTarget?) {
                if (!actionAllowed(profile, target) || !nodeSelection().canEdit(profile.id)) return
                if (target == null && profile.groupId == proxyGroup.id) {
                    val host = activity as? MainActivity ?: return
                    host.startActivity(profile.settingIntent(host, proxyGroup.type == GroupType.SUBSCRIPTION))
                    return
                }
                viewLifecycleOwner.lifecycleScope.launch {
                    val owner = withContext(Dispatchers.IO) {
                        val latest = SagerDatabase.proxyDao.getById(profile.id)
                        if (latest?.groupId == profile.groupId) SagerDatabase.groupDao.getById(profile.groupId) else null
                    } ?: return@launch
                    if (actionAllowed(profile, target) && nodeSelection().canEdit(profile.id)) {
                        val host = activity as? MainActivity ?: return@launch
                        host.startActivity(profile.settingIntent(host, owner.type == GroupType.SUBSCRIPTION))
                    }
                }
            }

            private fun currentReviewTarget() = (parentFragment as? ConfigurationFragment)?.captureReviewTarget()

            private fun bindActions(proxyEntity: ProxyEntity, isDualColumn: Boolean) {
                editButton.setOnClickListener {
                    editNode(proxyEntity, currentReviewTarget())
                }

                removeButton.setOnClickListener { removeProfile(proxyEntity, currentReviewTarget()) }
                val showActions = !select
                val canShare = showActions && proxyEntity.haveLink() && proxyEntity.haveStandardLink()
                shareLayout.isVisible = canShare && !isDualColumn
                editButton.isVisible = showActions && !isDualColumn
                removeButton.isVisible = showActions && !isDualColumn
                dualColumnMenu.isVisible = showActions && isDualColumn
                shareLayout.setOnClickListener(if (canShare && !isDualColumn) View.OnClickListener { anchor ->
                    val target = currentReviewTarget()
                    if (!actionAllowed(proxyEntity, target)) return@OnClickListener
                    val popup = PopupMenu(anchor.context, anchor)
                    popup.menuInflater.inflate(R.menu.profile_share_menu, popup.menu)
                    showNodePopup(anchor, popup.menu, target) { shareNode(proxyEntity, it.itemId, target) }
                } else null)
                shareLayer.setBackgroundColor(Color.TRANSPARENT)
                shareButton.setImageResource(R.drawable.ic_social_share)
                shareButton.setColorFilter(view.context.getColour(R.color.card_icon_tint))
                shareButton.isVisible = true

                bindSelection()
                dualColumnMenu.setOnClickListener(if (showActions && isDualColumn) View.OnClickListener { anchor ->
                    val target = currentReviewTarget()
                    if (actionAllowed(proxyEntity, target)) showDualColumnMenu(anchor, proxyEntity, canShare, target)
                } else null)
            }

            private fun applySelected(selected: Boolean) {
                card.strokeWidth = if (selected) selectedStrokeWidth else 0
            }

            private fun removeProfile(profile: ProxyEntity, target: ReviewTarget?) {
                if (!actionAllowed(profile, target) || !nodeSelection().canDelete(profile.id)) return
                if (target == null) {
                    deleteNodes(listOf(profile.id), groupId = profile.groupId)
                    return
                }
                val host = parentFragment as? ConfigurationFragment ?: return
                val owner = host.viewLifecycleOwnerLiveData.value ?: return
                owner.lifecycleScope.launch {
                    try {
                        host.stageNodeDeletion(listOf(profile.id), profile.groupId, review = target)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                        if (host.isCurrentReviewTarget(target)) host.snackbar(R.string.configuration_cleanup_changed).show()
                    }
                }
            }

            fun bindTraffic(profile: ProxyEntity, animate: Boolean = true) {
                val enabled = layoutManager !is GridLayoutManager && DataStore.profileTrafficStatistics
                val ctx = view.context
                val text = if (enabled && (profile.tx != 0L || profile.rx != 0L)) ctx.getString(
                    R.string.traffic, Formatter.formatFileSize(ctx, profile.tx), Formatter.formatFileSize(ctx, profile.rx)
                ) else null
                trafficBinding.bind(text, animate && latencyAttached && enabled)
            }

            private fun showNodePopup(anchor: View, menu: Menu, target: ReviewTarget?, onItem: (MenuItem) -> Boolean) {
                val host = parentFragment as? ConfigurationFragment ?: return
                if (target == null) FlMenu.show(anchor, menu, onItem)
                else {
                    host.dismissReviewPopup()
                    host.duplicateActionPopup = FlMenuPopup(anchor, menu, onItem, null, null).also { it.show() }
                }
            }

            private fun showDualColumnMenu(anchor: View, profile: ProxyEntity, canShare: Boolean, target: ReviewTarget?) {
                val popup = PopupMenu(anchor.context, anchor)
                popup.menuInflater.inflate(R.menu.double_column_item_menu, popup.menu)
                val selection = nodeSelection()
                popup.menu.findItem(R.id.action_edit)?.isEnabled = selection.canEdit(profile.id)
                popup.menu.findItem(R.id.action_delete)?.isEnabled = selection.canDelete(profile.id)
                val share = popup.menu.findItem(R.id.action_share)
                popup.menu.removeItem(R.id.action_share)
                if (canShare && share != null) {
                    val submenu = popup.menu.addSubMenu(share.groupId, share.itemId, share.order, share.title)
                    popup.menuInflater.inflate(R.menu.profile_share_menu, submenu)
                }
                showNodePopup(anchor, popup.menu, target) { item ->
                    if (!actionAllowed(profile, target)) return@showNodePopup false
                    when (item.itemId) {
                        R.id.action_edit -> {
                            editNode(profile, target)
                            true
                        }
                        R.id.action_delete -> {
                            removeProfile(profile, target)
                            true
                        }
                        else -> shareNode(profile, item.itemId, target)
                    }
                }
            }

            /** Resolve only via the saved group DNS; never reuse card IPs or call an attribution API. */
            private fun exportNodeLink(profile: ProxyEntity, target: ReviewTarget?, publish: (String) -> Unit) {
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val (result, unresolved) = withContext(Dispatchers.IO) {
                            val groupDns = SagerDatabase.groupDao.getById(profile.groupId)?.effectiveNodeDnsList().orEmpty()
                            val snapshot = io.nekohasekai.sagernet.ipinfo.NodeShareExport(groupDns)
                            profile.exportLink(false, snapshot.entryAddress(profile)) to snapshot.unresolvedCount
                        }
                        if (!actionAllowed(profile, target)) return@launch
                        publish(result)
                        if (unresolved != 0) {
                            (activity as? MainActivity)?.snackbar(R.string.share_entry_ip_unavailable)?.show()
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (actionAllowed(profile, target)) (activity as? MainActivity)?.snackbar(R.string.action_export_err)?.show()
                    }
                }
            }

            fun showCode(link: String, name: String) {
                QRCodeDialog(link, name).showAllowingStateLoss(parentFragmentManager)
            }

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                (activity as? MainActivity)?.snackbar(
                    if (success) R.string.action_export_msg else R.string.action_export_err
                )?.show()
            }

            private fun shareNode(profile: ProxyEntity, actionId: Int, target: ReviewTarget?): Boolean {
                if (!actionAllowed(profile, target)) return false
                try {
                    when (actionId) {
                        R.id.action_standard_qr -> {
                            val name = AddressRedactor.beanTitle(
                                profile.requireBean(),
                                DataStore.hideNodeAddress,
                            )
                            exportNodeLink(profile, target) {
                                showCode(it, name)
                            }
                        }
                        R.id.action_standard_clipboard -> exportNodeLink(profile, target, ::export)
                        R.id.action_node_link_file -> {
                            val name = AddressRedactor.beanTitle(profile.requireBean(), DataStore.hideNodeAddress)
                            exportNodeLink(profile, target) {
                                (parentFragment as? ConfigurationFragment)?.saveNodeLink(name, it)
                            }
                        }
                        else -> return false
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    (activity as? MainActivity)?.snackbar(Protocols.sanitizeErrorMessage(e.readableMessage))?.show()
                    return true
                }
                return true
            }
        }

    }

    private var pendingNodeLink: String? = null

    private fun saveNodeLink(name: String, link: String) {
        if (pendingNodeLink != null) return
        pendingNodeLink = link
        val filename = name.replace('/', '_').replace('\\', '_').take(100).ifBlank { "node" }
        try {
            exportNodeLink.launch("$filename.txt")
        } catch (e: RuntimeException) {
            pendingNodeLink = null
            Logs.w(e)
            snackbar(getString(R.string.action_export_err)).show()
        }
    }

    private val exportNodeLink =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { data ->
            val link = pendingNodeLink ?: return@registerForActivityResult
            pendingNodeLink = null
            if (data != null) {
                val resolver = context?.contentResolver ?: return@registerForActivityResult
                runOnDefaultDispatcher {
                    try {
                        val stream = resolver.openOutputStream(data)
                            ?: throw java.io.IOException("Failed to open output stream")
                        stream.bufferedWriter().use {
                            it.write(link)
                        }
                        onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(getString(R.string.action_export_msg)).show()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            if (!isAdded) return@onMainDispatcher
                            snackbar(Protocols.sanitizeErrorMessage(e.readableMessage)).show()
                        }
                    }

                }
            }
        }

}
