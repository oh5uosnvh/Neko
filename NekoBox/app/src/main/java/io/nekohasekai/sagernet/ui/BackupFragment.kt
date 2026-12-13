package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.showWithDialogBackdrop
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.backup.BackupArchive
import io.nekohasekai.sagernet.backup.BackupRepository
import io.nekohasekai.sagernet.backup.WebDavClient
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.databinding.BackupUnifiedBinding
import io.nekohasekai.sagernet.databinding.LayoutImportBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressBinding
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** pre26 backup workflow; transport and validation are shared by local and WebDAV restore. */
class BackupFragment : NamedFragment(R.layout.backup_unified) {
    override fun name0() = app.getString(R.string.backup)
    private var binding: BackupUnifiedBinding? = null
    private var busy = false
    private var pendingExport: File? = null
    private var restoreDialog: androidx.appcompat.app.AlertDialog? = null
    private var importDialog: androidx.appcompat.app.AlertDialog? = null
    internal val activeImportDialog get() = importDialog
    var content = "" // kept for callers of the original backup API

    private fun filename(zip: Boolean = false): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val version = BuildConfig.VERSION_NAME.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (zip) "nekobox_backup_${version}_$stamp.zip" else "nekobox_backup_$stamp.json"
    }

    private fun selection() = requireNotNull(binding).let {
        BackupRepository.Selection(it.backupConfigurations.isChecked, it.backupRules.isChecked, it.backupSettings.isChecked)
    }

    private fun webdav() = WebDavClient(DataStore.webdavServer.orEmpty(), DataStore.webdavPath.orEmpty(),
        DataStore.webdavUsername.orEmpty(), DataStore.webdavPassword.orEmpty())

    private fun setBusy(value: Boolean) {
        busy = value
        binding?.let {
            listOf(it.actionExport, it.actionShare, it.actionImportFile, it.backupToWebdav,
                it.restoreFromWebdav, it.webdavSettings, it.resetSettings).forEach { button -> button.isEnabled = !value }
            it.backupProgress.isVisible = value
        }
    }

    private fun operation(block: suspend () -> Unit) {
        if (busy || binding == null) return
        setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (isAdded && binding != null) snackbar(error.readableMessage).show() }
            finally { setBusy(false) }
        }
    }

    private val exportSettings = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val file = pendingExport
        pendingExport = null
        if (uri == null || file == null) { file?.delete(); return@registerForActivityResult }
        val resolver = app.contentResolver
        operation {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(resolver.openOutputStream(uri, "wt")) { "Cannot open export destination" }.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                }
                snackbar(getString(R.string.action_export_msg)).show()
            } finally { file.delete() }
        }
    }

    val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) operation { startImport(uri) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = BackupUnifiedBinding.bind(view)
        // Keep the file, not a multi-MiB byte array, across a SAF/configuration change.
        savedInstanceState?.getString("pending_backup_file")?.let { name ->
            if (name.startsWith("pending_backup_") && '/' !in name) pendingExport = File(app.cacheDir, name).takeIf { it.isFile }
        }
        val ui = requireNotNull(binding)
        if (savedInstanceState == null) {
            ui.backupConfigurations.isChecked = true
            ui.backupRules.isChecked = false
            ui.backupSettings.isChecked = false
        }
        ui.actionExport.setOnClickListener {
            val selected = selection()
            operation {
                pendingExport?.delete()
                pendingExport = withContext(Dispatchers.IO) {
                    File.createTempFile("pending_backup_", ".json", app.cacheDir).also {
                        try { it.writeText(BackupRepository.export(selected)) }
                        catch (error: Throwable) { it.delete(); throw error }
                    }
                }
                startFilesForResult(exportSettings, filename())
            }
        }
        ui.actionShare.setOnClickListener {
            val selected = selection()
            operation {
                val file = withContext(Dispatchers.IO) {
                    val dir = File(app.cacheDir, "share_backup").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    File(dir, filename()).also { it.writeText(BackupRepository.export(selected)) }
                }
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(app, BuildConfig.APPLICATION_ID + ".cache", file)),
                    getString(R.string.abc_shareactionprovider_share_with)))
            }
        }
        ui.actionImportFile.setOnClickListener { startFilesForResult(importFile, "*/*") }
        ui.webdavSettings.setOnClickListener { startActivity(Intent(requireContext(), WebDAVSettingsActivity::class.java)) }
        ui.backupToWebdav.setOnClickListener {
            val selected = selection()
            operation {
                withContext(Dispatchers.IO) {
                    webdav().upload(filename(true), BackupArchive.zip(BackupRepository.export(selected)))
                }
                snackbar(getString(R.string.backup_unified_upload_success)).show()
            }
        }
        ui.restoreFromWebdav.setOnClickListener {
            operation {
                val dav = webdav()
                val files = withContext(Dispatchers.IO) { dav.list() }
                require(files.isNotEmpty()) { getString(R.string.backup_unified_no_files) }
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_unified_select)
                    .setItems(files.map { it.name }.toTypedArray()) { _, index ->
                        operation {
                            val json = withContext(Dispatchers.IO) { dav.download(files[index], BackupRepository::parse) }
                            confirmImport(json)
                        }
                    }.setNegativeButton(android.R.string.cancel, null).showWithDialogBackdrop()
            }
        }
        ui.resetSettings.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                .setMessage(R.string.reset_settings_message).setNegativeButton(R.string.no, null)
                .setPositiveButton(R.string.yes) { _, _ ->
                    operation {
                        withContext(Dispatchers.IO) { DataStore.configurationStore.reset() }
                        triggerFullRestart(requireContext())
                    }
                }.show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingExport?.let { outState.putString("pending_backup_file", it.name) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        importDialog?.dismiss()
        importDialog = null
        restoreDialog?.dismiss()
        restoreDialog = null
        binding = null
        super.onDestroyView()
    }

    fun Parcelable.toBase64Str() = BackupRepository.encodeParcel(this)
    fun doBackup(profile: Boolean, rule: Boolean, setting: Boolean) =
        BackupRepository.export(BackupRepository.Selection(profile, rule, setting))

    suspend fun startImport(file: Uri) {
        val resolver = app.contentResolver
        val json = withContext(Dispatchers.IO) {
            requireNotNull(resolver.openInputStream(file)) { "Cannot open backup" }.use(BackupRepository::parse)
        }
        withContext(Dispatchers.Main) { confirmImport(json) }
    }

    internal fun confirmImport(json: JSONObject): androidx.appcompat.app.AlertDialog? {
        if (!isAdded || binding == null) return null
        val choices = LayoutImportBinding.inflate(layoutInflater)
        choices.backupConfigurations.isVisible = json.has("profiles")
        choices.backupConfigurations.isChecked = json.has("profiles")
        choices.backupRules.isVisible = json.has("rules")
        choices.backupRules.isChecked = false
        choices.backupSettings.isVisible = json.has("settings")
        choices.backupSettings.isChecked = false
        val mode = BackupImportMode(choices)
        return showImportDialog(MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import).setView(choices.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.backup_import) { _, _ ->
                val selected = BackupRepository.Selection(choices.backupConfigurations.isChecked,
                    choices.backupRules.isChecked, choices.backupSettings.isChecked)
                val activity = requireActivity()
                val appendMode = mode.append
                val recover = mode.recover
                operation {
                    if (recover) {
                        val plan = withContext(Dispatchers.IO) { BackupRepository.prepareRecovery(json, selected) }
                        confirmRecovery(plan)
                        return@operation
                    }
                    val plan = withContext(Dispatchers.IO) { BackupRepository.prepare(json, selected) }
                    if (appendMode) {
                        val added = withContext(Dispatchers.IO) { BackupRepository.append(plan) }
                        added.firstOrNull()?.let { group ->
                            GroupManager.iterator { groupRestored(group) }
                        }
                        if (!plan.rules.isNullOrEmpty()) ProfileManager.ruleIterator { onRestored() }
                        snackbar(getString(R.string.backup_import_append_success)).show()
                        return@operation
                    }
                    SagerNet.stopService()
                    kotlinx.coroutines.withTimeout(15000) {
                        while (DataStore.serviceState != io.nekohasekai.sagernet.bg.BaseService.State.Idle &&
                            DataStore.serviceState != io.nekohasekai.sagernet.bg.BaseService.State.Stopped) {
                            kotlinx.coroutines.delay(50)
                        }
                    }
                    val progress = LayoutProgressBinding.inflate(layoutInflater)
                    progress.content.text = getString(R.string.backup_importing)
                    restoreDialog = MaterialAlertDialogBuilder(activity).setView(progress.root).setCancelable(false).show()
                    try {
                        // Cancellation must not strand a committed DB without the required process restart.
                        withContext(NonCancellable) {
                            withContext(Dispatchers.IO) { BackupRepository.restore(plan) }
                            triggerFullRestart(activity)
                        }
                    } finally { restoreDialog?.dismiss(); restoreDialog = null }
                }
            })
    }

    private fun confirmRecovery(plan: BackupRepository.RestorePlan) {
        if (!isAdded || binding == null) return
        val report = requireNotNull(plan.recovery)
        val summary = getString(R.string.backup_import_recovery_counts,
            report.groups.recovered, report.groups.skipped, report.profiles.recovered, report.profiles.skipped,
            report.rules.recovered, report.rules.skipped, report.clearedGroupReferences)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.backup_import_recovery)
            .setMessage(summary)
            .setNegativeButton(android.R.string.cancel, null)
        if (report.groups.recovered + report.rules.recovered == 0) {
            dialog.setTitle(R.string.backup_import_recovery_empty)
        } else {
            dialog.setPositiveButton(R.string.backup_import_append) { _, _ ->
                operation {
                    val added = try {
                        withContext(Dispatchers.IO) { BackupRepository.append(plan) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        throw IllegalStateException(getString(R.string.backup_import_recovery_failed))
                    }
                    added.firstOrNull()?.let { group -> GroupManager.iterator { groupRestored(group) } }
                    if (!plan.rules.isNullOrEmpty()) ProfileManager.ruleIterator { onRestored() }
                    snackbar(getString(R.string.backup_import_append_success)).show()
                }
            }
        }
        showImportDialog(dialog)
    }

    private fun showImportDialog(builder: MaterialAlertDialogBuilder): androidx.appcompat.app.AlertDialog {
        importDialog?.dismiss()
        return builder.setOnDismissListener { dismissed ->
            if (importDialog === dismissed) importDialog = null
        }.showWithDialogBackdrop().also { importDialog = it }
    }

    fun finishImport(content: JSONObject, profile: Boolean, rule: Boolean, setting: Boolean) {
        BackupRepository.restore(BackupRepository.prepare(content, BackupRepository.Selection(profile, rule, setting)))
    }
}

/** Square controls act as one mutually exclusive choice. */
internal class BackupImportMode(private val choices: LayoutImportBinding) {
    private enum class Mode { OVERWRITE, APPEND, RECOVERY }
    private var mode = Mode.OVERWRITE
    val append get() = mode != Mode.OVERWRITE
    val recover get() = mode == Mode.RECOVERY
    private var overwriteSettings = false

    init {
        choices.importOverwrite.setOnClickListener { choose(Mode.OVERWRITE) }
        choices.importAppend.setOnClickListener { choose(Mode.APPEND) }
        choices.importRecovery.setOnClickListener { choose(Mode.RECOVERY) }
        choose(Mode.OVERWRITE)
    }

    private fun choose(next: Mode) {
        if (mode == Mode.OVERWRITE && next != mode) overwriteSettings = choices.backupSettings.isChecked
        if (next != mode) choices.backupSettings.isChecked = next == Mode.OVERWRITE && overwriteSettings
        mode = next
        choices.importOverwrite.isChecked = mode == Mode.OVERWRITE
        choices.importAppend.isChecked = mode == Mode.APPEND
        choices.importRecovery.isChecked = recover
        choices.backupSettings.isEnabled = !append
        choices.importSummary.setText(when (mode) {
            Mode.OVERWRITE -> R.string.backup_import_summary
            Mode.APPEND -> R.string.backup_import_append_summary
            Mode.RECOVERY -> R.string.backup_import_recovery_summary
        })
    }
}
