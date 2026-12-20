package io.nekohasekai.sagernet.fmt.openvpn

import android.os.Bundle
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.core.view.isVisible
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.R
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.Type

class OpenVPNSettingsActivity : ProfileSettingsActivity<OpenVPNBean>() {
    private val pbm = PreferenceBindingManager()
    private val fieldNames = listOf(
        "name", "serverAddress", "serverPort", "mode", "network", "username", "password",
        "address", "peerAddress", "peerAddressIPv6", "mtu", "certificate", "clientCertificate",
        "clientKey", "peerFingerprint", "tlsServerName", "tlsServerNameType", "tlsVersionMin",
        "tlsVersionMax", "controlWrapType", "controlWrapKey", "controlWrapDirection", "staticKey",
        "keyDirection", "cipher", "dataCiphers", "dataCiphersFallback", "auth", "advancedJson",
    )
    private val integerFields = setOf("serverPort", "mtu")
    private val fields = fieldNames.map { pbm.add(PreferenceBinding(if (it in integerFields) Type.TextToInt else Type.Text, it)) }

    override fun createEntity() = OpenVPNBean().applyDefaultValues()
    override fun OpenVPNBean.init() = pbm.writeToCacheAll(this)
    override fun OpenVPNBean.serialize() { pbm.fromCacheAll(this); initializeDefaultValues() }

    override suspend fun saveAndExit() {
        try { (requireBeanOrNew()).apply { serialize(); requireNotNull(serverPort?.takeIf { it in 1..65535 }) { getString(R.string.vpn_server_port) } } }
        catch (error: Exception) { onMainDispatcher { Toast.makeText(this@OpenVPNSettingsActivity, error.message ?: getString(R.string.vpn_editor_invalid), Toast.LENGTH_LONG).show() }; return }
        super.saveAndExit()
    }

    @Suppress("UNCHECKED_CAST")
    private fun requireBeanOrNew(): OpenVPNBean = if (DataStore.editingId == 0L) createEntity() else proxyEntity?.requireBean() as? OpenVPNBean ?: createEntity()

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.openvpn_preferences, rootKey)
        pbm.setPreferenceFragment(this)
        findPreference<EditTextPreference>(Key.SERVER_PORT)?.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        findPreference<EditTextPreference>("mtu")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        findPreference<EditTextPreference>("advancedJson")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("certificate")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("clientCertificate")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("clientKey")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("controlWrapKey")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("staticKey")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        val mode = findPreference<ListPreference>("mode")
        mode?.onPreferenceChangeListener = androidx.preference.Preference.OnPreferenceChangeListener { _, value ->
            val isStatic = value == "static_key"
            findPreference<androidx.preference.PreferenceCategory>("vpnOpenVpnTlsCategory")?.isVisible = !isStatic
            findPreference<androidx.preference.PreferenceCategory>("vpnOpenVpnStaticCategory")?.isVisible = isStatic
            true
        }
        val isStatic = mode?.value == "static_key"
        findPreference<androidx.preference.PreferenceCategory>("vpnOpenVpnTlsCategory")?.isVisible = !isStatic
        findPreference<androidx.preference.PreferenceCategory>("vpnOpenVpnStaticCategory")?.isVisible = isStatic
    }
}
