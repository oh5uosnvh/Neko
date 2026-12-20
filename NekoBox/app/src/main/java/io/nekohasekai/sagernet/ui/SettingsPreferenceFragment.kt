package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.showWithPreferenceMotion
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.proto.LatencySettings
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import libcore.Libcore
import moe.matsuri.nb4a.ui.*
import java.io.ByteArrayInputStream
import java.io.File
import java.security.cert.CertificateFactory

class SettingsPreferenceFragment : Pre26PreferenceFragment() {

    private lateinit var isProxyApps: SwitchPreference

    private lateinit var globalCustomConfig: EditConfigPreference

    private var customRootCaPref: Preference? = null

    private fun customRootCaFile(): File = File(SagerNet.application.filesDir, "ca.pem")

    private fun updateCustomRootCaSummary() {
        val file = customRootCaFile()
        customRootCaPref?.summary = if (file.isFile && file.length() > 0) {
            getString(R.string.custom_root_ca_installed, file.length())
        } else {
            getString(R.string.custom_root_ca_empty)
        }
    }

    private val importCustomRootCa =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            val appContext = context?.applicationContext ?: return@registerForActivityResult
            runOnDefaultDispatcher {
                runCatching {
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                        val maxBytes = 256 * 1024
                        val buf = input.readBytes()
                        require(buf.isNotEmpty() && buf.size <= maxBytes) {
                            "Certificate file must be between 1 byte and 256 KiB"
                        }
                        buf
                    } ?: error("Unable to read selected file")
                    val certs = CertificateFactory.getInstance("X.509")
                        .generateCertificates(ByteArrayInputStream(bytes))
                    require(certs.isNotEmpty()) { "No valid X.509 PEM certificate found" }
                    val target = customRootCaFile()
                    val tmp = File(target.parentFile, "ca.pem.tmp")
                    tmp.writeBytes(bytes)
                    check(tmp.renameTo(target)) { "Failed to save ca.pem" }
                    check(Libcore.updateRootCACerts(bytes)) { "Core rejected PEM certificates" }
                    onMainDispatcher {
                        if (!isAdded) return@onMainDispatcher
                        updateCustomRootCaSummary()
                        Toast.makeText(appContext, R.string.custom_root_ca_imported, Toast.LENGTH_SHORT).show()
                        needRestart()
                    }
                }.onFailure { err ->
                    Logs.w(err)
                    onMainDispatcher {
                        if (!isAdded) return@onMainDispatcher
                        Toast.makeText(
                            appContext,
                            getString(R.string.custom_root_ca_invalid, err.readableMessage),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        listView.layoutManager = FixedLinearLayoutManager(listView)
    }

    private val reloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        needReload()
        true
    }

    private fun configureLatencyPreferences() {
        val address = findPreference<Preference>(Key.CONNECTION_TEST_URL)!!
        address.summaryProvider = Preference.SummaryProvider<Preference> { DataStore.connectionTestURL }
        address.setOnPreferenceClickListener {
            showLatencyAddressDialog(address)
            true
        }
    }

    private fun showLatencyAddressDialog(preference: Preference) {
        showLatencyAddressDialog(requireContext(), DataStore.connectionTestAddress, groupOnly = false) { address ->
            DataStore.saveConnectionTestAddress(requireNotNull(address))
            preference.summaryProvider = Preference.SummaryProvider<Preference> { DataStore.connectionTestURL }
        }
    }

    companion object {
    internal fun showLatencyAddressDialog(context: android.content.Context, initial: LatencySettings.Address?,
        groupOnly: Boolean, onSave: (LatencySettings.Address?) -> Unit): androidx.appcompat.app.AlertDialog {
        val builder = MaterialAlertDialogBuilder(context)
        val content = android.view.LayoutInflater.from(builder.context).inflate(R.layout.layout_latency_address_dialog, null)
        fun presetSwitch(rowId: Int, preset: LatencySettings.Preset): ReferenceSwitch {
            val row = content.findViewById<View>(rowId)
            val toggle = row.findViewById<ReferenceSwitch>(R.id.latency_preset_switch)
            toggle.contentDescription = preset.origin
            row.findViewById<TextView>(R.id.latency_preset_label).apply {
                text = preset.origin
                setOnClickListener { toggle.performClick() }
                isFocusable = false
            }
            return toggle
        }
        val cloudflare = presetSwitch(R.id.latency_cloudflare, LatencySettings.Preset.CLOUDFLARE)
        val gstatic = presetSwitch(R.id.latency_gstatic, LatencySettings.Preset.GSTATIC)
        val custom = content.findViewById<EditText>(R.id.latency_custom_url)
        val concurrency = content.findViewById<EditText>(R.id.latency_concurrency)
        val timeout = content.findViewById<EditText>(R.id.latency_timeout)
        cloudflare.isChecked = initial?.preset == LatencySettings.Preset.CLOUDFLARE
        gstatic.isChecked = initial?.preset == LatencySettings.Preset.GSTATIC
        custom.setText(initial?.custom.orEmpty())
        if (groupOnly) {
            content.findViewById<View>(R.id.latency_global_separator).visibility = View.GONE
            (concurrency.parent as View).visibility = View.GONE
            (timeout.parent as View).visibility = View.GONE
            custom.setHint(R.string.latency_group_inherit)
        } else {
            concurrency.setText(DataStore.connectionTestConcurrent.toString())
            timeout.setText(DataStore.connectionTestTimeoutMs.toString())
        }
        fun updateCustomField() {
            custom.isEnabled = !cloudflare.isChecked && !gstatic.isChecked
            custom.error = null
        }
        cloudflare.setOnCheckedChangeListener { _, checked ->
            if (checked) gstatic.isChecked = false
            updateCustomField()
        }
        gstatic.setOnCheckedChangeListener { _, checked ->
            if (checked) cloudflare.isChecked = false
            updateCustomField()
        }
        updateCustomField()

        val dialog = builder.setTitle(R.string.connection_test_url).setView(content)
            .setPositiveButton(R.string.save, null).setNegativeButton(android.R.string.cancel, null).showWithPreferenceMotion()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val preset = when {
                cloudflare.isChecked -> LatencySettings.Preset.CLOUDFLARE
                gstatic.isChecked -> LatencySettings.Preset.GSTATIC
                else -> null
            }
            val text = custom.text.toString()
            val selected = if (groupOnly) LatencySettings.groupAddressOnSave(preset, text)
                else LatencySettings.addressOnSave(preset, text)
            if (selected == null && !(groupOnly && preset == null && text.isBlank())) {
                custom.requestFocus()
                custom.error = context.getString(R.string.latency_custom_url_invalid)
                return@setOnClickListener
            }
            if (groupOnly) {
                onSave(selected)
                dialog.dismiss()
                return@setOnClickListener
            }
            val timeoutMs = timeout.text.toString().trim().toIntOrNull()
            if (timeoutMs == null || timeoutMs !in 1..LatencySettings.MAX_TIMEOUT_MS) {
                timeout.requestFocus()
                timeout.error = context.getString(R.string.latency_timeout_invalid, LatencySettings.MAX_TIMEOUT_MS)
                return@setOnClickListener
            }
            DataStore.connectionTestTimeoutMs = timeoutMs
            DataStore.connectionTestConcurrent = concurrency.text.toString().trim().toIntOrNull()
                ?: LatencySettings.DEFAULT_CONCURRENCY
            onSave(selected)
            dialog.dismiss()
        }
        return dialog
    }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        DataStore.initGlobal()
        addPreferencesFromResource(R.xml.global_preferences)
        configureLatencyPreferences()
        SubscriptionUserAgentDialog.bind(
            host = this,
            group = false,
            globalMask = { DataStore.subscriptionUaMask },
            mask = { DataStore.subscriptionUaMask },
            custom = { DataStore.subscriptionUaCustom },
        ) { mask, custom ->
            if (DataStore.subscriptionUaMask != mask) DataStore.subscriptionUaMask = mask
            if (DataStore.subscriptionUaCustom != custom) DataStore.subscriptionUaCustom = custom
        }

        findPreference<ColorPickerPreference>(Key.APP_THEME)!!.onThemeSaved = {
            Theme.apply(app)
            ActivityCompat.recreate(requireActivity())
        }

        val nightTheme = findPreference<SimpleMenuPreference>(Key.NIGHT_THEME)!!
        nightTheme.setOnPreferenceChangeListener { _, newTheme ->
            (requireActivity() as ThemedActivity).changeNightMode((newTheme as String).toInt())
            true
        }
        val mixedPort = findPreference<EditTextPreference>(Key.MIXED_PORT)!!
        val serviceMode = findPreference<Preference>(Key.SERVICE_MODE)!!
        val allowAccess = findPreference<Preference>(Key.ALLOW_ACCESS)!!
        val appendHttpProxy = findPreference<SwitchPreference>(Key.APPEND_HTTP_PROXY)!!

        val showDirectSpeed = findPreference<SwitchPreference>(Key.SHOW_DIRECT_SPEED)!!
        val ipv6Mode = findPreference<Preference>(Key.IPV6_MODE)!!
        val trafficSniffing = findPreference<Preference>(Key.TRAFFIC_SNIFFING)!!

        val bypassLan = findPreference<SwitchPreference>(Key.BYPASS_LAN)!!
        val bypassLanInCore = findPreference<SwitchPreference>(Key.BYPASS_LAN_IN_CORE)!!

        val remoteDns = findPreference<EditTextPreference>(Key.REMOTE_DNS)!!
        val directDns = findPreference<EditTextPreference>(Key.DIRECT_DNS)!!
        val enableDnsRouting = findPreference<SwitchPreference>(Key.ENABLE_DNS_ROUTING)!!
        val enableFakeDns = findPreference<SwitchPreference>(Key.ENABLE_FAKEDNS)!!

        val logLevel = findPreference<LongClickListPreference>(Key.LOG_LEVEL)!!
        val mtu = findPreference<MTUPreference>(Key.MTU)!!
        globalCustomConfig = findPreference(Key.GLOBAL_CUSTOM_CONFIG)!!
        globalCustomConfig.useConfigStore(Key.GLOBAL_CUSTOM_CONFIG)

        logLevel.dialogLayoutResource = R.layout.layout_loglevel_help
        logLevel.setOnPreferenceChangeListener { _, _ ->
            needRestart()
            true
        }
        logLevel.setOnLongClickListener {
            if (context == null) return@setOnLongClickListener true

            val view = EditText(context).apply {
                inputType = EditorInfo.TYPE_CLASS_NUMBER
                var size = DataStore.logBufSize
                if (size == 0) size = 50
                setText(size.toString())
            }

            MaterialAlertDialogBuilder(requireContext()).setTitle("Log buffer size (kb)")
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val parsed = view.text.toString().trim().toIntOrNull()
                    DataStore.logBufSize = if (parsed == null || parsed <= 0) 50 else parsed
                    needRestart()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showWithPreferenceMotion()
            true
        }

        mixedPort.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)

        val metedNetwork = findPreference<Preference>(Key.METERED_NETWORK)!!
        if (Build.VERSION.SDK_INT < 28) {
            metedNetwork.remove()
        } else {
            metedNetwork.onPreferenceChangeListener = reloadListener
        }
        isProxyApps = findPreference(Key.PROXY_APPS)!!
        isProxyApps.setOnPreferenceChangeListener { _, newValue ->
            startActivity(Intent(activity, AppManagerActivity::class.java))
            if (newValue as Boolean) DataStore.dirty = true
            newValue
        }

        val profileTrafficStatistics =
            findPreference<SwitchPreference>(Key.PROFILE_TRAFFIC_STATISTICS)!!
        val speedInterval = findPreference<SimpleMenuPreference>(Key.SPEED_INTERVAL)!!
        profileTrafficStatistics.isEnabled = speedInterval.value.toString() != "0"
        profileTrafficStatistics.onPreferenceChangeListener = reloadListener
        speedInterval.setOnPreferenceChangeListener { _, newValue ->
            profileTrafficStatistics.isEnabled = newValue.toString() != "0"
            needReload()
            true
        }

        serviceMode.setOnPreferenceChangeListener { _, _ ->
            if (DataStore.serviceState.started) SagerNet.stopService()
            true
        }

        val tunImplementation = findPreference<SimpleMenuPreference>(Key.TUN_IMPLEMENTATION)!!
        val resolveDestination = findPreference<SwitchPreference>(Key.RESOLVE_DESTINATION)!!
        val acquireWakeLock = findPreference<SwitchPreference>(Key.ACQUIRE_WAKE_LOCK)!!
        val enableClashAPI = findPreference<SwitchPreference>(Key.ENABLE_CLASH_API)!!
        enableClashAPI.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            // WHY: OnPreferenceChangeListener runs before AndroidX Preference writes to Room;
            // persist immediately so the `:bg` reload reads the updated flag instead of the stale value.
            DataStore.enableClashAPI = enabled
            (activity as MainActivity?)?.refreshNavMenu(enabled)
            if (DataStore.serviceState.connected) {
                SagerNet.reloadService(io.nekohasekai.sagernet.bg.ReloadReason.ClashApiChanged)
            } else {
                needReload()
            }
            true
        }

        val alwaysFindProcess = findPreference<SwitchPreference>(Key.ALWAYS_FIND_PROCESS)!!
        alwaysFindProcess.setOnPreferenceChangeListener { _, newValue ->
            // Commit the value before the background process rebuilds its config.
            DataStore.alwaysFindProcess = newValue as Boolean
            if (DataStore.serviceState.connected) {
                SagerNet.reloadService()
            } else {
                needReload()
            }
            true
        }

        mixedPort.onPreferenceChangeListener = reloadListener
        appendHttpProxy.onPreferenceChangeListener = reloadListener
        showDirectSpeed.onPreferenceChangeListener = reloadListener
        trafficSniffing.onPreferenceChangeListener = reloadListener
        bypassLan.onPreferenceChangeListener = reloadListener
        bypassLanInCore.onPreferenceChangeListener = reloadListener
        mtu.onPreferenceChangeListener = reloadListener

        enableFakeDns.onPreferenceChangeListener = reloadListener
        remoteDns.onPreferenceChangeListener = reloadListener
        directDns.onPreferenceChangeListener = reloadListener
        enableDnsRouting.onPreferenceChangeListener = reloadListener
        findPreference<Preference>("domain_strategy_for_remote")?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>("domain_strategy_for_direct")?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>("domain_strategy_for_server")?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.GLOBAL_ALLOW_INSECURE)?.onPreferenceChangeListener = reloadListener

        ipv6Mode.onPreferenceChangeListener = reloadListener
        allowAccess.onPreferenceChangeListener = reloadListener

        resolveDestination.onPreferenceChangeListener = reloadListener
        tunImplementation.onPreferenceChangeListener = reloadListener
        acquireWakeLock.onPreferenceChangeListener = reloadListener
        globalCustomConfig.onPreferenceChangeListener = reloadListener

        customRootCaPref = findPreference<Preference>(Key.CUSTOM_ROOT_CA)?.apply {
            updateCustomRootCaSummary()
            setOnPreferenceClickListener {
                val file = customRootCaFile()
                val builder = MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.custom_root_ca)
                    .setMessage(R.string.custom_root_ca_dialog_msg)
                    .setPositiveButton(R.string.custom_root_ca_import) { _, _ ->
                        startFilesForResult(importCustomRootCa, "*/*")
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                if (file.isFile) {
                    builder.setNeutralButton(R.string.custom_root_ca_clear) { _, _ ->
                        file.delete()
                        Libcore.updateRootCACerts(ByteArray(0))
                        updateCustomRootCaSummary()
                        Toast.makeText(requireContext(), R.string.custom_root_ca_cleared, Toast.LENGTH_SHORT).show()
                        needRestart()
                    }
                }
                builder.show()
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (::isProxyApps.isInitialized) {
            isProxyApps.isChecked = DataStore.proxyApps
        }
        if (::globalCustomConfig.isInitialized) {
            globalCustomConfig.notifyChanged()
        }
        updateCustomRootCaSummary()
    }

}
