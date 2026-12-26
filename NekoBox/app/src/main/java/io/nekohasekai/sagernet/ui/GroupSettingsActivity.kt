package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.ViewCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.preference.*
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.BatchGroupImport
import io.nekohasekai.sagernet.group.BatchSubscriptionUpdates
import io.nekohasekai.sagernet.group.SubscriptionNames
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.OutboundPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import moe.matsuri.nb4a.ui.SimpleMenuPreference

@Suppress("UNCHECKED_CAST")
class GroupSettingsActivity(
    @LayoutRes resId: Int = R.layout.layout_config_settings,
) : ThemedActivity(resId),
    OnPreferenceDataStoreChangeListener {

    private lateinit var frontProxyPreference: OutboundPreference
    private lateinit var landingProxyPreference: OutboundPreference
    private var savedAdoptedDns: Boolean = false
    private var initialNodeDnsText: String = ""
    private var savedSubscriptionLink: String = ""
    private val batchLinks by lazy { intent.getStringArrayListExtra(EXTRA_BATCH_LINKS).orEmpty() }
    private val batchFiles by lazy { IntentCompat.getParcelableArrayListExtra(intent, EXTRA_BATCH_FILES, Uri::class.java).orEmpty() }
    private val batchType get() = when {
        batchLinks.isNotEmpty() -> GroupType.SUBSCRIPTION
        batchFiles.isNotEmpty() -> GroupType.BASIC
        else -> null
    }
    private val batchSave by lazy { ViewModelProvider(this)[BatchSave::class.java] }

    class BatchSave : ViewModel() {
        sealed interface Status {
            data object Idle : Status
            data object Saving : Status
            data object Failed : Status
            data class Saved(val groupId: Long) : Status
        }

        val status = MutableStateFlow<Status>(Status.Idle)

        fun start(template: ProxyGroup, links: List<String>, files: List<Uri>) {
            if (status.value != Status.Idle) return
            status.value = Status.Saving
            viewModelScope.launch {
                try {
                    val created = BatchGroupImport.create(template, links, files)
                    val first = created.first()
                    runOnDefaultDispatcher {
                        runCatching { GroupManager.iterator { groupRestored(first) } }
                        if (links.isNotEmpty()) {
                            runCatching { SubscriptionUpdater.reconfigureUpdater() }
                            BatchSubscriptionUpdates.run(created) { group ->
                                GroupUpdater.executeUpdate(group, byUser = true)
                            }
                        }
                    }
                    status.value = Status.Saved(first.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status.value = Status.Failed
                }
            }
        }
    }

    /** Populate the editor from Room, including manual DNS saved by older releases. */
    fun ProxyGroup.init() {
        DataStore.groupName = name ?: ""
        DataStore.groupType = type
        DataStore.groupOrder = if (order == GroupOrder.CUSTOM_MANUAL) GroupOrder.CUSTOM else
            order.takeIf { it in GroupOrder.ORIGIN..GroupOrder.CUSTOM } ?: GroupOrder.ORIGIN
        DataStore.groupIsSelector = isSelector
        DataStore.groupSubscriptionFilterMode = subscriptionFilterMode
        DataStore.groupSubscriptionFilterInclude = subscriptionFilterIncludePattern
        DataStore.groupSubscriptionFilterExclude = subscriptionFilterExcludePattern
        DataStore.groupConfigurationFilterMode = configurationFilterMode
        DataStore.groupConfigurationFilterInclude = configurationFilterIncludePattern
        DataStore.groupConfigurationFilterExclude = configurationFilterExcludePattern

        DataStore.frontProxy = frontProxy
        DataStore.landingProxy = landingProxy
        DataStore.frontProxyTmp = if (frontProxy >= 0) 3 else 0
        DataStore.landingProxyTmp = if (landingProxy >= 0) 3 else 0

        val subscription = subscription ?: SubscriptionBean().applyDefaultValues()
        DataStore.subscriptionLink = subscription.link!!
        DataStore.subscriptionForceResolve = subscription.forceResolve!!
        DataStore.subscriptionDeduplication = subscription.deduplication!!
        DataStore.subscriptionUpdateWhenConnectedOnly = subscription.updateWhenConnectedOnly!!
        val customUserAgent = subscription.customUserAgent.orEmpty()
        DataStore.subscriptionUserAgent = customUserAgent
        // Old subscriptions had a custom UA but no preset mask. Keep it as an explicit override.
        DataStore.subscriptionGroupUaMask = if (subscription.userAgentPresetMask == SubscriptionUserAgentDialog.INHERIT_GLOBAL &&
            customUserAgent.isNotBlank()
        ) 0 else subscription.userAgentPresetMask
        DataStore.subscriptionAutoUpdate = subscription.autoUpdate!!
        DataStore.subscriptionAutoUpdateDelay = subscription.autoUpdateDelay!!
        initialNodeDnsText = (manualNodeDns() ?: if (dohEnabled && dohOverride == null &&
            type == GroupType.SUBSCRIPTION && subscription.autoAdoptNodeDns == true)
            subscription.adoptedNodeDns else null).orEmpty()
        DataStore.subscriptionNodeDns = initialNodeDnsText
        DataStore.groupDirectDns = directDnsOverride.orEmpty()
        DataStore.groupConnectionTestOverride = connectionTestOverride
        DataStore.subscriptionAutoAdoptNodeDns = subscription.autoAdoptNodeDns == true
        savedAdoptedDns = !subscription.adoptedNodeDns.isNullOrBlank()
        savedSubscriptionLink = subscription.link.orEmpty()
    }

    /** Store the group preference independently of the subscription source. */
    fun ProxyGroup.serialize() {
        type = batchType ?: DataStore.groupType
        if (order != GroupOrder.CUSTOM_MANUAL || DataStore.groupOrder != GroupOrder.CUSTOM) {
            order = DataStore.groupOrder
        }
        isSelector = DataStore.groupIsSelector
        subscriptionFilterMode = DataStore.groupSubscriptionFilterMode
        subscriptionFilterIncludePattern = DataStore.groupSubscriptionFilterInclude
        subscriptionFilterExcludePattern = DataStore.groupSubscriptionFilterExclude
        configurationFilterMode = DataStore.groupConfigurationFilterMode
        configurationFilterIncludePattern = DataStore.groupConfigurationFilterInclude
        configurationFilterExcludePattern = DataStore.groupConfigurationFilterExclude

        frontProxy = if (DataStore.frontProxyTmp == 3) DataStore.frontProxy else -1
        landingProxy = if (DataStore.landingProxyTmp == 3) DataStore.landingProxy else -1

        val isSubscription = type == GroupType.SUBSCRIPTION
        name = SubscriptionNames.explicitTitle(DataStore.groupName) ?: if (isSubscription) {
            SubscriptionNames.fromUrl(DataStore.subscriptionLink)
        } else name
        // Keep the subscription source and its settings independently of the active
        // group type. Switching to Local must not destroy the URL or its preferences.
        val savedSubscription = subscription ?: if (DataStore.subscriptionLink.isNotBlank()) {
            SubscriptionBean().applyDefaultValues()
        } else null
        subscription = savedSubscription?.apply {
            if (link != DataStore.subscriptionLink) {
                // An adopted resolver and cached raw config belong to the exact old source.
                adoptedNodeDns = ""
                subscriptionUserinfo = ""
                if (id > 0L) io.nekohasekai.sagernet.group.SubscriptionConfigStore.delete(id)
            }
            link = DataStore.subscriptionLink
            forceResolve = DataStore.subscriptionForceResolve
            deduplication = DataStore.subscriptionDeduplication
            updateWhenConnectedOnly = DataStore.subscriptionUpdateWhenConnectedOnly
            userAgentPresetMask = DataStore.subscriptionGroupUaMask
            customUserAgent = if (userAgentPresetMask == SubscriptionUserAgentDialog.INHERIT_GLOBAL) {
                ""
            } else {
                DataStore.subscriptionUserAgent
            }
            autoUpdate = DataStore.subscriptionAutoUpdate
            autoUpdateDelay = DataStore.subscriptionAutoUpdateDelay
            autoAdoptNodeDns = DataStore.subscriptionAutoAdoptNodeDns
        }
        if (DataStore.subscriptionNodeDns.trim() != initialNodeDnsText.trim()) {
            val editedDns = DataStore.subscriptionNodeDns
            saveManualNodeDns(editedDns)
            if (editedDns.isBlank()) dohOverride = ""
        }
        directDnsOverride = DataStore.groupDirectDns.trim().takeIf { it.isNotEmpty() }
        connectionTestOverride = DataStore.groupConnectionTestOverride
    }

    fun needSave(): Boolean {
        if (!DataStore.dirty) return false
        return true
    }

    fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.group_preferences)
        if (batchType != null) {
            findPreference<Preference>(Key.GROUP_NAME)?.apply {
                setTitle(R.string.batch_group_name_prefix)
                summaryProvider = null
                setSummary(R.string.batch_group_name_hint)
            }
            findPreference<Preference>(Key.GROUP_TYPE)?.isVisible = false
            findPreference<Preference>(Key.SUBSCRIPTION_LINK)?.isVisible = false
            findPreference<Preference>("editSubscriptionConfig")?.isVisible = false
        }

        val probe = findPreference<Preference>(Key.GROUP_CONNECTION_TEST_URL)!!
        fun updateProbeSummary() {
            probe.summary = io.nekohasekai.sagernet.bg.proto.LatencySettings
                .readGroupAddress(DataStore.groupConnectionTestOverride)?.url
                ?: getString(R.string.latency_group_inherited, DataStore.connectionTestURL)
        }
        updateProbeSummary()
        probe.setOnPreferenceClickListener {
            val settings = io.nekohasekai.sagernet.bg.proto.LatencySettings
            SettingsPreferenceFragment.showLatencyAddressDialog(requireContext(),
                settings.readGroupAddress(DataStore.groupConnectionTestOverride), groupOnly = true) { address ->
                val stored = settings.writeGroupAddress(address)
                if (stored != DataStore.groupConnectionTestOverride) {
                    DataStore.groupConnectionTestOverride = stored
                    DataStore.dirty = true
                    updateProbeSummary()
                }
            }
            true
        }

        frontProxyPreference = findPreference(Key.GROUP_FRONT_PROXY)!!
        frontProxyPreference.apply {
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == "3") {
                    selectProfileForAddFront.launch(
                        Intent(this@GroupSettingsActivity, ProfileSelectActivity::class.java)
                    )
                    false
                } else {
                    true
                }
            }
        }
        landingProxyPreference = findPreference(Key.GROUP_LANDING_PROXY)!!
        landingProxyPreference.apply {
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == "3") {
                    selectProfileForAddLanding.launch(
                        Intent(this@GroupSettingsActivity, ProfileSelectActivity::class.java)
                    )
                    false
                } else {
                    true
                }
            }
        }

        val groupType = findPreference<SimpleMenuPreference>(Key.GROUP_TYPE)!!
        val groupSubscription = findPreference<PreferenceCategory>(Key.GROUP_SUBSCRIPTION)!!
        val subscriptionUpdate = findPreference<PreferenceCategory>(Key.SUBSCRIPTION_UPDATE)!!
        val subscriptionUserAgent = SubscriptionUserAgentDialog.bind(
            host = this,
            group = true,
            globalMask = { DataStore.subscriptionUaMask },
            mask = { DataStore.subscriptionGroupUaMask },
            custom = { DataStore.subscriptionUserAgent },
        ) { mask, custom ->
            if (DataStore.subscriptionGroupUaMask != mask || DataStore.subscriptionUserAgent != custom) {
                DataStore.subscriptionGroupUaMask = mask
                DataStore.subscriptionUserAgent = custom
                DataStore.dirty = true
            }
        }

        fun updateGroupType(groupType: Int = DataStore.groupType) {
            val isSubscription = groupType == GroupType.SUBSCRIPTION
            groupSubscription.isVisible = isSubscription
            subscriptionUpdate.isVisible = isSubscription
            subscriptionUserAgent.isVisible = isSubscription
        }
        updateGroupType()

        val groupFilterMode = findPreference<SimpleMenuPreference>("groupNodeFilterMode")!!
        val groupFilterEditor = findPreference<Preference>("groupNodeFilterPatterns")!!
        fun filterScopeFor(type: Int) = if (type == GroupType.SUBSCRIPTION)
            io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION
        else io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION
        fun selectedFilter() = io.nekohasekai.sagernet.group.GroupNodeFilter(
            io.nekohasekai.sagernet.group.GroupNodeFilterMode.fromCode(
                if (filterScopeFor(DataStore.groupType) == io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION)
                    DataStore.groupSubscriptionFilterMode else DataStore.groupConfigurationFilterMode
            ),
            if (filterScopeFor(DataStore.groupType) == io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION)
                DataStore.groupSubscriptionFilterInclude else DataStore.groupConfigurationFilterInclude,
            if (filterScopeFor(DataStore.groupType) == io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION)
                DataStore.groupSubscriptionFilterExclude else DataStore.groupConfigurationFilterExclude,
        )
        fun updateFilterUi() {
            val filter = selectedFilter()
            groupFilterMode.value = filter.mode.code.toString()
            groupFilterEditor.isVisible = filter.mode != io.nekohasekai.sagernet.group.GroupNodeFilterMode.NONE
            groupFilterEditor.summary = listOfNotNull(filter.includePattern.takeIf { it.isNotBlank() },
                filter.excludePattern.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank {
                getString(R.string.group_filter_patterns_summary)
            }
        }
        groupFilterMode.setOnPreferenceChangeListener { _, value ->
            val filter = selectedFilter().copy(mode = io.nekohasekai.sagernet.group.GroupNodeFilterMode.fromCode(value.toString().toIntOrNull() ?: 0))
            when (filterScopeFor(DataStore.groupType)) {
                io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION -> DataStore.groupSubscriptionFilterMode = filter.mode.code
                io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION -> DataStore.groupConfigurationFilterMode = filter.mode.code
            }
            DataStore.dirty = true
            groupFilterMode.value = filter.mode.code.toString()
            updateFilterUi()
            true
        }
        groupFilterEditor.setOnPreferenceClickListener {
            val current = selectedFilter()
            val sheet = LargeEditorSheet(this@GroupSettingsActivity, R.string.group_filter_patterns, null)

            fun patternInput(hintRes: Int, value: String): AppCompatEditText =
                AppCompatEditText(this@GroupSettingsActivity).apply {
                    hint = getString(hintRes)
                    setText(value)
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setSingleLine(false)
                    minLines = 3
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                    setTextColor(androidx.core.content.ContextCompat.getColor(
                        this@GroupSettingsActivity, R.color.surge_text_primary))
                    background = largeEditorInputOutline()
                    backgroundTintList = null
                    setPadding(resources.getDimensionPixelSize(R.dimen.settings_card_inset),
                        resources.getDimensionPixelSize(R.dimen.settings_card_gap),
                        resources.getDimensionPixelSize(R.dimen.settings_card_inset),
                        resources.getDimensionPixelSize(R.dimen.settings_card_gap))
                }

            val includeInput = patternInput(R.string.group_filter_include_hint, current.includePattern)
            val excludeInput = patternInput(R.string.group_filter_exclude_hint, current.excludePattern)
            val body = android.widget.LinearLayout(this@GroupSettingsActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(androidx.appcompat.widget.AppCompatTextView(this@GroupSettingsActivity).apply {
                    text = getString(R.string.group_filter_prompt)
                    setTextColor(androidx.core.content.ContextCompat.getColor(
                        this@GroupSettingsActivity, R.color.surge_text_secondary))
                    textSize = 14f
                }, android.widget.LinearLayout.LayoutParams(-1, -2))
                addView(androidx.appcompat.widget.AppCompatTextView(this@GroupSettingsActivity).apply {
                    text = getString(R.string.group_filter_include)
                    setTextColor(androidx.core.content.ContextCompat.getColor(
                        this@GroupSettingsActivity, R.color.surge_text_primary))
                    textSize = 16f
                }, android.widget.LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = resources.getDimensionPixelSize(R.dimen.settings_card_gap)
                })
                addView(includeInput, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
                addView(androidx.appcompat.widget.AppCompatTextView(this@GroupSettingsActivity).apply {
                    text = getString(R.string.group_filter_exclude)
                    setTextColor(androidx.core.content.ContextCompat.getColor(
                        this@GroupSettingsActivity, R.color.surge_text_primary))
                    textSize = 16f
                }, android.widget.LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = resources.getDimensionPixelSize(R.dimen.settings_card_gap)
                })
                addView(excludeInput, android.widget.LinearLayout.LayoutParams(-1, 0, 1f).apply {
                    topMargin = resources.getDimensionPixelSize(R.dimen.settings_card_gap)
                })
            }
            sheet.setBody(body)
            sheet.trash.visibility = View.GONE
            sheet.save.setOnClickListener {
                val next = current.copy(includePattern = includeInput.text?.toString().orEmpty(),
                    excludePattern = excludeInput.text?.toString().orEmpty())
                val mode = io.nekohasekai.sagernet.group.GroupNodeFilterMode.fromCode(
                    groupFilterMode.value?.toIntOrNull() ?: 0)
                try { next.copy(mode = mode).validate() } catch (_: IllegalArgumentException) {
                    includeInput.error = getString(R.string.group_filter_pattern_invalid)
                    return@setOnClickListener
                }
                when (filterScopeFor(DataStore.groupType)) {
                    io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION -> {
                        DataStore.groupSubscriptionFilterInclude = next.includePattern
                        DataStore.groupSubscriptionFilterExclude = next.excludePattern
                    }
                    io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION -> {
                        DataStore.groupConfigurationFilterInclude = next.includePattern
                        DataStore.groupConfigurationFilterExclude = next.excludePattern
                    }
                }
                DataStore.dirty = true
                updateFilterUi()
                sheet.dismiss()
            }
            sheet.show()
            true
        }
        updateFilterUi()
        groupType.setOnPreferenceChangeListener { _, value ->
            val type = (value as String).toInt()
            updateGroupType(type)
            DataStore.groupType = type
            updateFilterUi()
            true
        }

        val subscriptionAutoUpdate =
            findPreference<SwitchPreference>(Key.SUBSCRIPTION_AUTO_UPDATE)!!
        val subscriptionAutoUpdateDelay =
            findPreference<EditTextPreference>(Key.SUBSCRIPTION_AUTO_UPDATE_DELAY)!!

        subscriptionAutoUpdateDelay.isEnabled = subscriptionAutoUpdate.isChecked
        subscriptionAutoUpdateDelay.setOnPreferenceChangeListener { _, newValue ->
            val delay = (newValue as String).toIntOrNull()
            if (delay == null) {
                false
            } else {
                delay >= 15
            }
        }
        subscriptionAutoUpdate.setOnPreferenceChangeListener { _, newValue ->
            subscriptionAutoUpdateDelay.isEnabled = (newValue as Boolean)
            true
        }

        // 多端点输入框需要多行：AndroidX 的 EditTextPreference 对话框默认单行，
        // 多行内容会被压成一行显示，看起来像"只有一个端点"。
        findPreference<EditTextPreference>(Key.SUBSCRIPTION_NODE_DNS)?.setOnBindEditTextListener { editText ->
            editText.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            editText.setSingleLine(false)
            editText.minLines = 3
            editText.maxLines = 8
            editText.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        findPreference<EditTextPreference>(Key.SUBSCRIPTION_NODE_DNS)?.setOnPreferenceChangeListener { _, newValue ->
            // 多端点容错：每行一个端点，第一行为主端点，其余为镜像。任一行非法即拒绝保存。
            val lines = (newValue as? String).orEmpty()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            lines.isEmpty() || runCatching {
                lines.forEach {
                    moe.matsuri.nb4a.SingBoxDnsServerParser.parseGroupNodeDns(it, "dns-group-validate")
                }
            }.onFailure {
                // Resolver paths can contain credentials; errors must not echo the entered URL.
                Toast.makeText(this@GroupSettingsActivity, R.string.group_node_dns_invalid, Toast.LENGTH_SHORT).show()
            }.isSuccess
        }
        findPreference<Preference>("editSubscriptionConfig")?.setOnPreferenceClickListener {
            val currentGroupId = DataStore.editingId
            if (currentGroupId <= 0L) {
                Toast.makeText(
                    this@GroupSettingsActivity,
                    R.string.subscription_config_save_group_first,
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                startActivity(
                    Intent(this@GroupSettingsActivity, SubscriptionConfigActivity::class.java).apply {
                        putExtra(SubscriptionConfigActivity.EXTRA_GROUP_ID, currentGroupId)
                    }
                )
            }
            true
        }
        findPreference<EditTextPreference>(Key.GROUP_DIRECT_DNS)?.setOnBindEditTextListener { input ->
            input.setSingleLine(false)
        }
        findPreference<EditTextPreference>(Key.GROUP_DIRECT_DNS)?.setOnPreferenceChangeListener { _, value ->
            val valid = runCatching {
                (value as? String).orEmpty().split(',', '\n').map(String::trim).filter(String::isNotEmpty).forEach {
                    moe.matsuri.nb4a.SingBoxDnsServerParser.parse(it, "dns-direct-validate")
                }
            }.isSuccess
            if (!valid) Toast.makeText(this@GroupSettingsActivity, R.string.group_direct_dns_invalid, Toast.LENGTH_SHORT).show()
            valid
        }
        findPreference<Preference>("groupDnsManager")?.apply {
            isVisible = DataStore.editingId > 0
            setOnPreferenceClickListener {
                PrivateDnsDialogHelper.showManagerForGroup(this@GroupSettingsActivity, DataStore.editingId)
                true
            }
        }
        updateNodeDnsStatus(this)
    }

    /** Show the source of the yet-to-be-saved DNS setting, never its credential-bearing URL. */
    private fun updateNodeDnsStatus(fragment: PreferenceFragmentCompat) {
        val manual = DataStore.subscriptionNodeDns.isNotBlank()
        fragment.findPreference<EditTextPreference>(Key.SUBSCRIPTION_NODE_DNS)?.apply {
            // 摘要显示端点数，让用户直接看出主备是否都保存了。
            val count = DataStore.subscriptionNodeDns.lineSequence().count { it.trim().isNotEmpty() }
            setSummary(
                if (manual) resources.getQuantityString(
                    R.plurals.group_node_dns_count, count, count,
                ) else getString(R.string.group_dns_multi_hint)
            )
        }
        val status = when {
            manual -> R.string.group_node_dns_manual
            !DataStore.subscriptionAutoAdoptNodeDns -> R.string.group_node_dns_default
            savedAdoptedDns && savedSubscriptionLink == DataStore.subscriptionLink -> R.string.group_node_dns_adopted
            else -> R.string.group_node_dns_waiting
        }
        fragment.findPreference<Preference>("subscriptionNodeDnsStatus")?.setSummary(status)
    }

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                runOnDefaultDispatcher {
                    (requireActivity() as GroupSettingsActivity).saveAndExit()
                }
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @Parcelize
    data class GroupIdArg(val groupId: Long) : Parcelable
    class DeleteConfirmationDialogFragment : AlertDialogFragment<GroupIdArg, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.delete_group_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                val host = requireActivity()
                val id = arg.groupId
                runOnDefaultDispatcher {
                    val removed = GroupManager.deleteGroupUndoable(id) != null
                    onMainDispatcher {
                        if (removed) host.finish()
                        else Toast.makeText(host, R.string.durable_delete_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
            }
            setNegativeButton(R.string.no, null)
        }
    }

    companion object {
        const val EXTRA_GROUP_ID = "id"
        internal const val EXTRA_CREATED_GROUP_ID = "created_group_id"
        internal const val EXTRA_SUBSCRIPTION_LINK = "subscription_link"
        internal const val EXTRA_SUGGESTED_NAME = "suggested_subscription_name"
        private const val EXTRA_BATCH_LINKS = "batch_subscription_links"
        private const val EXTRA_BATCH_FILES = "batch_local_sources"

        internal fun batchIntent(context: Context, links: List<String> = emptyList(), files: List<Uri> = emptyList()): Intent {
            require(links.isNotEmpty() xor files.isNotEmpty())
            require(links.size <= 64 && files.size <= 64 && links.all { it.length <= 4096 } && links.sumOf(String::length) <= 65536)
            require(files.all { it.scheme == "content" && it.toString().length <= 4096 } && files.sumOf { it.toString().length } <= 65536)
            return Intent(context, GroupSettingsActivity::class.java).apply {
                if (links.isNotEmpty()) putStringArrayListExtra(EXTRA_BATCH_LINKS, ArrayList(links))
                if (files.isNotEmpty()) {
                    putParcelableArrayListExtra(EXTRA_BATCH_FILES, ArrayList(files))
                    clipData = ClipData.newRawUri("", files.first()).apply {
                        files.drop(1).forEach { addItem(ClipData.Item(it)) }
                    }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
    }

    @SuppressLint("CommitTransaction")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ConfigurationEditorMotion.isEntry(this)) onBackPressedDispatcher.addCallback(this) { onSupportNavigateUp() }
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(if (batchType == null) R.string.group_settings else R.string.batch_group_settings_title)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        if (batchType != null) lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                batchSave.status.collect { status ->
                    invalidateOptionsMenu()
                    when (status) {
                        BatchSave.Status.Failed -> {
                            Toast.makeText(this@GroupSettingsActivity, R.string.batch_group_save_failed, Toast.LENGTH_LONG).show()
                            batchSave.status.value = BatchSave.Status.Idle
                        }
                        is BatchSave.Status.Saved -> {
                            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_CREATED_GROUP_ID, status.groupId))
                            finish()
                        }
                        else -> Unit
                    }
                }
            }
        }

        if (savedInstanceState == null) {
            val editingId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
            DataStore.editingId = editingId
            runOnDefaultDispatcher {
                if (editingId == 0L) {
                    val link = intent.getStringExtra(EXTRA_SUBSCRIPTION_LINK)?.takeIf { it.isNotBlank() }
                    if (batchType != null) ProxyGroup(type = checkNotNull(batchType)).init()
                    else if (link == null) ProxyGroup().init()
                    else ProxyGroup(name = intent.getStringExtra(EXTRA_SUGGESTED_NAME) ?: SubscriptionNames.fromUrl(link),
                        type = GroupType.SUBSCRIPTION).apply {
                        subscription = SubscriptionBean().applyDefaultValues().apply { this.link = link }
                    }.init()
                } else {
                    val entity = SagerDatabase.groupDao.getById(editingId)
                    if (entity == null) {
                        onMainDispatcher {
                            finish()
                        }
                        return@runOnDefaultDispatcher
                    }
                    entity.init()
                }

                onMainDispatcher {
                    if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) {
                        return@onMainDispatcher
                    }
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.settings, MyPreferenceFragmentCompat())
                        .commit()

                    DataStore.dirty = false
                    DataStore.profileCacheStore.registerChangeListener(this@GroupSettingsActivity)
                }
            }

        } else {
            DataStore.profileCacheStore.registerChangeListener(this)
            runOnDefaultDispatcher {
                val sub = SagerDatabase.groupDao.getById(DataStore.editingId)?.subscription
                onMainDispatcher {
                    if (isFinishing || isDestroyed) return@onMainDispatcher
                    savedAdoptedDns = !sub?.adoptedNodeDns.isNullOrBlank()
                    savedSubscriptionLink = sub?.link.orEmpty()
                    val existing = supportFragmentManager.findFragmentById(R.id.settings) as? PreferenceFragmentCompat
                    if (existing != null) {
                        updateNodeDnsStatus(existing)
                    } else if (!supportFragmentManager.isStateSaved) {
                        // Recover if Activity rotated before the initial async Room load committed the fragment.
                        supportFragmentManager.beginTransaction()
                            .replace(R.id.settings, MyPreferenceFragmentCompat())
                            .commit()
                    }
                }
            }
        }
    }

    /** Save the user's explicit resolver without performing a subscription refresh. */
    suspend fun saveAndExit() {
        if (batchType != null) {
            onMainDispatcher { startBatchSave() }
            return
        }
        val editingId = DataStore.editingId
        if (editingId in GroupUpdater.updating) {
            onMainDispatcher { Toast.makeText(this@GroupSettingsActivity, R.string.group_settings_updating, Toast.LENGTH_SHORT).show() }
            return
        }
        if (editingId == 0L) {
            val group = GroupManager.createGroup(ProxyGroup().apply { serialize() })
            if (group.type == GroupType.SUBSCRIPTION && !group.subscription?.link.isNullOrBlank()) {
                GroupUpdater.startUpdate(group, true)
            }
            onMainDispatcher {
                setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_CREATED_GROUP_ID, group.id))
                finish()
            }
            return
        } else if (needSave()) {
            val entity = SagerDatabase.groupDao.getById(editingId)
            if (entity != null) {
                val oldType = entity.type
                val oldLink = entity.subscription?.link.orEmpty()
                val oldServerDns = entity.manualNodeDns()
                val oldDirectDns = entity.directDnsOverride
                GroupManager.updateGroup(entity.apply { serialize() })
                if (oldType == GroupType.SUBSCRIPTION && entity.type != GroupType.SUBSCRIPTION) {
                    SubscriptionUpdater.reconfigureUpdater()
                }
                if (DataStore.serviceState.connected &&
                    (oldServerDns != entity.manualNodeDns() || oldDirectDns != entity.directDnsOverride)
                ) onMainDispatcher { SagerNet.reloadService() }
                val linkChanged = entity.type == GroupType.SUBSCRIPTION &&
                    entity.subscription?.link.orEmpty() != oldLink
                val becameSubscription = entity.type == GroupType.SUBSCRIPTION && oldType != GroupType.SUBSCRIPTION
                if ((linkChanged || becameSubscription) && !entity.subscription?.link.isNullOrBlank()) {
                    GroupUpdater.startUpdate(entity, true)
                }
            }
        }
        finish()
    }

    private fun startBatchSave() {
        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved || batchSave.status.value != BatchSave.Status.Idle) return
        val template = ProxyGroup().apply {
            serialize()
            name = SubscriptionNames.explicitTitle(DataStore.groupName)
        }
        batchSave.start(template, batchLinks, batchFiles)
    }

    private fun childFragment(): MyPreferenceFragmentCompat? =
        supportFragmentManager.findFragmentById(R.id.settings) as? MyPreferenceFragmentCompat

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.profile_config_menu, menu)
        if (batchType != null) {
            menu.findItem(R.id.action_delete)?.isVisible = false
            menu.findItem(R.id.action_apply)?.isEnabled = batchSave.status.value == BatchSave.Status.Idle
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            return onSupportNavigateUp()
        }
        return childFragment()?.onOptionsItemSelected(item) == true || super.onOptionsItemSelected(item)
    }

    override fun onBackPressed() {
        if (batchType != null && batchSave.status.value == BatchSave.Status.Saving) return
        if (needSave()) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        } else super.onBackPressed()
    }

    override fun onSupportNavigateUp(): Boolean {
        if (batchType != null && batchSave.status.value == BatchSave.Status.Saving) return true
        if (needSave()) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        } else if (ConfigurationEditorMotion.isEntry(this) || !super.onSupportNavigateUp()) {
            finish()
        }
        return true
    }

    override fun onDestroy() {
        DataStore.profileCacheStore.unregisterChangeListener(this)
        super.onDestroy()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key != Key.PROFILE_DIRTY) {
            DataStore.dirty = true
        }
        if (key == Key.SUBSCRIPTION_NODE_DNS || key == Key.SUBSCRIPTION_AUTO_ADOPT_NODE_DNS || key == Key.SUBSCRIPTION_LINK) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val fragment = supportFragmentManager.findFragmentById(R.id.settings) as? PreferenceFragmentCompat
                    if (fragment != null) updateNodeDnsStatus(fragment)
                }
            }
        }
    }

    class MyPreferenceFragmentCompat : Pre26PreferenceFragment() {

        var activity: GroupSettingsActivity? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.profileCacheStore
            try {
                activity = (requireActivity() as GroupSettingsActivity).apply {
                    createPreferences(savedInstanceState, rootKey)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    SagerNet.application,
                    "Error on createPreferences, please try again.",
                    Toast.LENGTH_SHORT
                ).show()
                Logs.e(e)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)
        }

        override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
            R.id.action_delete -> {
                if (DataStore.editingId == 0L) {
                    requireActivity().finish()
                } else {
                    DeleteConfirmationDialogFragment().apply {
                        arg(GroupIdArg(DataStore.editingId))
                        key()
                    }.show(parentFragmentManager, null)
                }
                true
            }

            R.id.action_apply -> {
                runOnDefaultDispatcher {
                    activity?.saveAndExit()
                }
                true
            }

            else -> false
        }

    }

    object PasswordSummaryProvider : Preference.SummaryProvider<EditTextPreference> {

        override fun provideSummary(preference: EditTextPreference): CharSequence {
            val text = preference.text
            return if (text.isNullOrBlank()) {
                preference.context.getString(androidx.preference.R.string.not_set)
            } else {
                "\u2022".repeat(text.length)
            }
        }

    }

    val selectProfileForAddFront = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(
                it.data!!.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0)
            ) ?: return@runOnDefaultDispatcher
            DataStore.frontProxy = profile.id
            onMainDispatcher {
                frontProxyPreference.value = "3"
            }
        }
    }

    val selectProfileForAddLanding = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(
                it.data!!.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0)
            ) ?: return@runOnDefaultDispatcher
            DataStore.landingProxy = profile.id
            onMainDispatcher {
                landingProxyPreference.value = "3"
            }
        }
    }

}
