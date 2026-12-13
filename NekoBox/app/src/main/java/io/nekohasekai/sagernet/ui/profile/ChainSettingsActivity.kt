package io.nekohasekai.sagernet.ui.profile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutChainHopBinding
import io.nekohasekai.sagernet.databinding.LayoutChainSettingsBinding
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ui.ProfileSelectActivity
import moe.matsuri.nb4a.Protocols
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChainSettingsActivity : ProfileSettingsActivity<ChainBean>(R.layout.layout_chain_settings) {

    private lateinit var binding: LayoutChainSettingsBinding
    private val adapter = HopsAdapter()
    private var draft = ChainDraft.fromSaved(emptyList())
    private var ready = false
    private var loadJob: Job? = null
    private var pendingPick: Int? = null
    private var choosingProfile = false
    private val profiles = hashMapOf<Long, ProxyEntity>()
    private var parentCache: Bundle? = null
    private var editedSource = 0L
    private val editingSource get() = parentCache != null

    private val editSource = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val cache = parentCache ?: return@registerForActivityResult
        val sourceId = editedSource
        DataStore.editingId = cache.getLong("id")
        DataStore.editingGroup = cache.getLong("group")
        DataStore.profileName = cache.getString("name").orEmpty()
        DataStore.serverProtocol = cache.getString("protocol").orEmpty()
        (supportFragmentManager.findFragmentById(R.id.settings) as? PreferenceFragmentCompat)
            ?.findPreference<EditTextPreference>(Key.PROFILE_NAME)?.text = DataStore.profileName
        DataStore.dirty = cache.getBoolean("dirty")
        parentCache = null
        editedSource = 0L
        updateActions()
        lifecycleScope.launch {
            loadJob?.join()
            val refreshed = withContext(Dispatchers.IO) { ProfileManager.getProfile(sourceId) }
            if (refreshed == null) profiles.remove(sourceId) else profiles[sourceId] = refreshed
            adapter.notifyDataSetChanged()
        }
    }

    private fun editSourceProfile(position: Int) {
        if (!ready || choosingProfile || editingSource) return
        val profile = draft.slots.getOrNull(position)?.let(profiles::get) ?: return
        lifecycleScope.launch {
            val subscription = withContext(Dispatchers.IO) {
                SagerDatabase.groupDao.getById(profile.groupId)?.type == GroupType.SUBSCRIPTION
            }
            if (isFinishing || choosingProfile || editingSource || draft.slots.getOrNull(position) != profile.id) return@launch
            // The child profile editor owns the same temporary settings store until it returns.
            parentCache = Bundle().apply {
                putLong("id", DataStore.editingId)
                putLong("group", DataStore.editingGroup)
                putString("name", DataStore.profileName)
                putString("protocol", DataStore.serverProtocol)
                putBoolean("dirty", DataStore.dirty)
            }
            editedSource = profile.id
            updateActions()
            try {
                editSource.launch(profile.settingIntent(this@ChainSettingsActivity, subscription))
            } catch (_: android.content.ActivityNotFoundException) {
                parentCache = null
                editedSource = 0L
                updateActions()
            }
        }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (!editingSource) super.onPreferenceDataStoreChanged(store, key)
    }

    override fun createEntity() = ChainBean()

    override fun ChainBean.init() {
        DataStore.profileName = name.orEmpty()
        DataStore.serverProtocol = proxies.orEmpty().joinToString(",")
    }

    override fun ChainBean.serialize() {
        name = DataStore.profileName
        proxies = draft.profileIds.toMutableList()
        initializeDefaultValues()
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.name_preferences)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        parentCache = savedInstanceState?.getBundle(STATE_PARENT_CACHE)
        editedSource = savedInstanceState?.getLong(STATE_EDITED_SOURCE) ?: 0L
        super.onCreate(savedInstanceState)
        supportActionBar?.setTitle(R.string.chain_settings)
        // Bind the existing content view installed by ProfileSettingsActivity.
        binding = LayoutChainSettingsBinding.bind(findViewById<ViewGroup>(android.R.id.content).getChildAt(0))
        pendingPick = savedInstanceState?.getInt(STATE_PICK, NO_PICK)?.takeIf { it != NO_PICK }
        choosingProfile = savedInstanceState?.getBoolean(STATE_CHOOSING) == true
        binding.configurationList.apply {
            layoutManager = FixedLinearLayoutManager(this)
            adapter = this@ChainSettingsActivity.adapter
        }
        binding.chainAddServer.setOnClickListener { pickProfile(APPEND) }
        binding.chainTestExit.setOnClickListener { showDraftExitLatency() }
        updateActions()

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                return if (ready && !choosingProfile && !editingSource && draft.slots.getOrNull(viewHolder.bindingAdapterPosition) != null) {
                    super.getDragDirs(recyclerView, viewHolder)
                } else 0
            }

            override fun canDropOver(recyclerView: RecyclerView, current: RecyclerView.ViewHolder,
                                     target: RecyclerView.ViewHolder): Boolean =
                draft.slots.getOrNull(target.bindingAdapterPosition) != null

            override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
                                target: RecyclerView.ViewHolder): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == to || draft.slots.getOrNull(from) == null || draft.slots.getOrNull(to) == null) return false
                // Preserve the original real-card swap; placeholders and separators stay put.
                draft = draft.swap(from, to)
                DataStore.dirty = true
                adapter.notifyItemMoved(from, to)
                if (to > from + 1) adapter.notifyItemMoved(to - 1, from)
                if (from > to + 1) adapter.notifyItemMoved(to + 1, from)
                adapter.notifyItemChanged(from, SLOT_POSITION)
                adapter.notifyItemChanged(to, SLOT_POSITION)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        }).attachToRecyclerView(binding.configurationList)

        // The restored PreferenceFragment may have created its view during super.onCreate.
        if (savedInstanceState != null) loadDraft(savedInstanceState)
    }

    override fun PreferenceFragmentCompat.viewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<RecyclerView>(androidx.preference.R.id.recycler_view)?.apply {
            layoutParams = layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        }
        if (::binding.isInitialized) loadDraft(savedInstanceState)
    }

    private fun loadDraft(state: Bundle?) {
        if (loadJob != null) return
        draft = state?.getLongArray(STATE_DRAFT)?.let(ChainDraft::restore) ?: ChainDraft.fromSaved(
            DataStore.serverProtocol.split(',').mapNotNull { it.toLongOrNull() },
        )
        loadJob = lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { ProfileManager.getProfiles(draft.profileIds.distinct()) }
            profiles.putAll(loaded.associateBy { it.id })
            ready = true
            adapter.notifyDataSetChanged()
            updateActions()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (loadJob != null) outState.putLongArray(STATE_DRAFT, draft.snapshot())
        outState.putBoolean(STATE_CHOOSING, choosingProfile)
        pendingPick?.let { outState.putInt(STATE_PICK, it) }
        parentCache?.let { outState.putBundle(STATE_PARENT_CACHE, it) }
        outState.putLong(STATE_EDITED_SOURCE, editedSource)
    }

    override suspend fun saveAndExit() {
        // Do not let an early toolbar tap replace a legacy chain with the loading placeholder state.
        val loaded = withContext(Dispatchers.Main.immediate) { loadJob?.join(); ready && !editingSource && !choosingProfile }
        if (loaded) super.saveAndExit()
    }

    private fun applyDraft(newDraft: ChainDraft) {
        if (newDraft.slots == draft.slots) return
        draft = newDraft
        DataStore.dirty = true
        adapter.notifyDataSetChanged()
        updateActions()
    }

    private fun updateActions() {
        binding.chainAddServer.isEnabled = ready && !choosingProfile && !editingSource && draft.hasEmptySlot
        binding.chainTestExit.isEnabled = ready && !choosingProfile && !editingSource
    }

    private val selectProfile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = pendingPick
        val profileId = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
        if (target == null || result.resultCode != Activity.RESULT_OK || profileId == 0L) {
            finishPick()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            try {
                loadJob?.join()
                val editingId = DataStore.editingId
                val profile = withContext(Dispatchers.IO) { ProfileManager.getProfile(profileId) }
                if (profile == null) return@launch
                if (withContext(Dispatchers.IO) { hasCycle(profile, editingId, emptySet()) }) {
                    MaterialAlertDialogBuilder(this@ChainSettingsActivity)
                        .setTitle(R.string.circular_reference)
                        .setMessage(R.string.circular_reference_sum)
                        .setPositiveButton(android.R.string.ok, null).show()
                    return@launch
                }
                profiles[profile.id] = profile
                when {
                    target == APPEND -> applyDraft(draft.add(profile.id))
                    target in draft.slots.indices -> applyDraft(draft.replace(target, profile.id))
                }
            } finally {
                finishPick()
            }
        }
    }

    private fun hasCycle(profile: ProxyEntity, editingId: Long, ancestors: Set<Long>): Boolean {
        if (profile.id == editingId || profile.id in ancestors) return true
        val members = profile.chainBean?.proxies.orEmpty()
        return editingId in members || ProfileManager.getProfiles(members).any {
            hasCycle(it, editingId, ancestors + profile.id)
        }
    }

    private fun pickProfile(target: Int) {
        if (!ready || choosingProfile || editingSource) return
        pendingPick = target
        choosingProfile = true
        updateActions()
        selectProfile.launch(Intent(this, ProfileSelectActivity::class.java).apply {
            draft.slots.getOrNull(target)?.let(profiles::get)?.let {
                putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
            }
        })
    }

    private fun finishPick() {
        pendingPick = null
        choosingProfile = false
        updateActions()
    }

    /** Actual production URLTest. The overrides let instrumentation use a synthetic loopback URL. */
    internal suspend fun testDraftExitLatency(urlOverride: String? = null, timeoutOverride: Int? = null): Int {
        val testProfile = withContext(Dispatchers.Main.immediate) {
            loadJob?.join()
            check(ready && !editingSource && !choosingProfile)
            val ids = draft.profileIds
            check(draft.slots.firstOrNull() != null && draft.slots.lastOrNull() != null) {
                getString(R.string.chain_latency_empty)
            }
            check(ids.all { it in profiles }) { getString(R.string.chain_latency_unavailable) }
            // Keep the group/identity for its test URL, DNS, front/landing policy and cycle guard.
            // This is a new object: neither the edited Room row nor the running VPN is touched.
            ProxyEntity(id = DataStore.editingId, groupId = DataStore.editingGroup).putBean(ChainBean().apply {
                name = DataStore.profileName
                proxies = ids.toMutableList()
                initializeDefaultValues()
            })
        }
        return withContext(Dispatchers.IO) {
            val url = urlOverride ?: DataStore.connectionTestUrlForGroup(testProfile.groupId)
            UrlTest(url, timeoutOverride ?: DataStore.connectionTestTimeoutMs).doTest(testProfile)
        }
    }

    private fun showDraftExitLatency() {
        var test: Job? = null
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chain_test_exit)
            .setMessage(R.string.connection_test_testing)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { test?.cancel() }
        dialog.show()
        test = lifecycleScope.launch {
            val message = try {
                getString(R.string.chain_latency_result, testDraftExitLatency())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                getString(R.string.connection_test_error, Protocols.sanitizeErrorMessage(e.readableMessage))
            }
            dialog.setMessage(message)
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setText(android.R.string.ok)
        }
    }

    private inner class HopsAdapter : RecyclerView.Adapter<HopHolder>() {
        override fun getItemCount() = if (ready) draft.slots.size else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            HopHolder(LayoutChainHopBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: HopHolder, position: Int) = holder.bind(position)

        override fun onBindViewHolder(holder: HopHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) super.onBindViewHolder(holder, position, payloads)
            else holder.bindPosition(position)
        }
    }

    private inner class HopHolder(private val row: LayoutChainHopBinding) : RecyclerView.ViewHolder(row.root) {
        init {
            row.chainHopEmpty.setOnClickListener { atPosition(::pickProfile) }
            row.chainHopCard.setOnClickListener { atPosition(::pickProfile) }
            row.chainHopEdit.setOnClickListener { atPosition(::editSourceProfile) }
            row.chainHopRemove.setOnClickListener { atPosition { applyDraft(draft.remove(it)) } }
        }

        private inline fun atPosition(action: (Int) -> Unit) {
            val position = bindingAdapterPosition
            if (ready && !choosingProfile && !editingSource && position != RecyclerView.NO_POSITION) action(position)
        }

        fun bindPosition(position: Int) {
            row.chainHopConnector.isVisible = position != draft.exitIndex
            row.chainHopEmpty.setText(
                if (position == 0) R.string.chain_slot_front else R.string.chain_slot_exit,
            )
        }

        fun bind(position: Int) {
            bindPosition(position)
            val id = draft.slots[position]
            row.chainHopCard.isVisible = id != null
            row.chainHopEmpty.isVisible = id == null
            if (id != null) {
                val profile = profiles[id]
                row.chainHopName.text = profile?.displayName() ?: getString(R.string.chain_missing_profile, id)
                row.chainHopProtocol.text = profile?.displayType() ?: getString(R.string.chain_missing_protocol)
                row.chainHopEdit.isVisible = profile != null
            }
        }
    }

    private companion object {
        const val APPEND = -1
        const val NO_PICK = -2
        const val STATE_PICK = "chain_draft_pick"
        const val STATE_CHOOSING = "chain_draft_choosing"
        const val STATE_DRAFT = "chain_draft_slots"
        const val STATE_PARENT_CACHE = "chain_draft_parent_cache"
        const val STATE_EDITED_SOURCE = "chain_draft_edited_source"
        const val SLOT_POSITION = "chain_slot_position"
    }
}
