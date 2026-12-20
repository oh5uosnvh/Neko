package io.nekohasekai.sagernet.fmt.openconnect

import android.os.Bundle
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.core.view.isVisible
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

class OpenConnectSettingsActivity : ProfileSettingsActivity<OpenConnectBean>() {
    private val pbm = PreferenceBindingManager()
    private val fieldNames = listOf(
        "name", "serverAddress", "serverPort", "serverPath", "flavor", "username", "password",
        "authGroup", "tokenMode", "tokenSecret", "tlsServerName", "noUdp", "mtu",
        "certificateAuthority", "clientCertificate", "clientKey", "clientKeyPassword", "peerFingerprint", "advancedJson",
    )
    private val fields = fieldNames.map { pbm.add(PreferenceBinding(if (it == "serverPort" || it == "mtu") Type.TextToInt else Type.Text, it)) }

    override fun createEntity() = OpenConnectBean().applyDefaultValues()
    override fun OpenConnectBean.init() = pbm.writeToCacheAll(this)
    override fun OpenConnectBean.serialize() { pbm.fromCacheAll(this); initializeDefaultValues() }

    override suspend fun saveAndExit() {
        try { (requireBeanOrNew()).apply { serialize(); requireNotNull(serverPort?.takeIf { it in 1..65535 }) { getString(R.string.vpn_server_port) } } }
        catch (error: Exception) { onMainDispatcher { Toast.makeText(this@OpenConnectSettingsActivity, error.message ?: getString(R.string.vpn_editor_invalid), Toast.LENGTH_LONG).show() }; return }
        super.saveAndExit()
    }

    @Suppress("UNCHECKED_CAST")
    private fun requireBeanOrNew(): OpenConnectBean = if (DataStore.editingId == 0L) createEntity() else proxyEntity?.requireBean() as? OpenConnectBean ?: createEntity()

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.openconnect_preferences, rootKey)
        pbm.setPreferenceFragment(this)
        findPreference<EditTextPreference>("serverPort")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        findPreference<EditTextPreference>("mtu")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        findPreference<EditTextPreference>("advancedJson")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("certificateAuthority")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("clientCertificate")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<EditTextPreference>("clientKey")?.setOnBindEditTextListener(EditTextPreferenceModifiers.Monospace)
        findPreference<ListPreference>("tokenMode")?.onPreferenceChangeListener = androidx.preference.Preference.OnPreferenceChangeListener { _, value ->
            findPreference<EditTextPreference>("tokenSecret")?.isVisible = value != ""
            true
        }
        findPreference<EditTextPreference>("tokenSecret")?.isVisible = !findPreference<ListPreference>("tokenMode")?.value.isNullOrEmpty()
    }
}
