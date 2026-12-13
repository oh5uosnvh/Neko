package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.text.InputType
import androidx.activity.addCallback
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.widget.useCardSurface
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.backup.WebDavClient
import io.nekohasekai.sagernet.database.DataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WebDAVSettingsActivity : ThemedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ConfigurationEditorMotion.isEntry(this)) onBackPressedDispatcher.addCallback(this) { finish() }
        setContentView(R.layout.backup_unified_webdav_settings)
        setSupportActionBar(findViewById<Toolbar>(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.backup_unified_webdav_settings)
            setDisplayHomeAsUpEnabled(true)
        }
        if (supportFragmentManager.findFragmentById(R.id.backup_unified_settings) == null) {
            supportFragmentManager.beginTransaction().replace(R.id.backup_unified_settings, WebDAVSettingsFragment()).commitNow()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    class WebDAVSettingsFragment : Pre26PreferenceFragment() {
        private var testing = false

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.configurationStore
            setPreferencesFromResource(R.xml.backup_unified_webdav_preferences, rootKey)
            for (key in listOf(Key.WEBDAV_SERVER, Key.WEBDAV_USERNAME, Key.WEBDAV_PASSWORD, Key.WEBDAV_PATH)) {
                findPreference<EditTextPreference>(key)?.apply {
                    setOnBindEditTextListener { input ->
                        input.setSingleLine()
                        input.inputType = when (key) {
                            Key.WEBDAV_PASSWORD -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            Key.WEBDAV_SERVER -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        }
                        input.setSelection(input.text.length)
                    }
                    summaryProvider = if (key == Key.WEBDAV_PASSWORD) Preference.SummaryProvider<EditTextPreference> {
                        if (it.text.isNullOrEmpty()) "" else "••••••••"
                    } else EditTextPreference.SimpleSummaryProvider.getInstance()
                }
            }
            findPreference<Preference>("backup_unified_webdav_test")?.setOnPreferenceClickListener { pref ->
                if (!testing) {
                    testing = true
                    pref.isEnabled = false
                    viewLifecycleOwner.lifecycleScope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                WebDavClient(DataStore.webdavServer.orEmpty(), DataStore.webdavPath.orEmpty(),
                                    DataStore.webdavUsername.orEmpty(), DataStore.webdavPassword.orEmpty()).test()
                            }
                            view?.let { Snackbar.make(it, R.string.backup_unified_test_success, Snackbar.LENGTH_LONG).useCardSurface().show() }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) {
                            view?.let { Snackbar.make(it, getString(R.string.backup_unified_test_failed, error.message.orEmpty()), Snackbar.LENGTH_LONG).useCardSurface().show() }
                        } finally { testing = false; pref.isEnabled = true }
                    }
                }
                true
            }
        }
    }
}
