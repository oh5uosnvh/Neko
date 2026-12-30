package io.nekohasekai.sagernet.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.group.GroupClipboardExport
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import kotlinx.coroutines.*
import java.io.Writer

/** A null search snapshot means all group candidates, not an unfiltered export. */
internal class GroupExportSelection(
    val groupId: Long,
    val searchMatches: LongArray?,
    val pendingDeletionIds: Set<Long>,
    val hideFailed: Boolean,
    val blockedKeywords: List<String>,
) {
    val hasRowRestrictions: Boolean
        get() = searchMatches != null || pendingDeletionIds.isNotEmpty() || hideFailed || blockedKeywords.isNotEmpty()

    fun includes(id: Long, ownerId: Long, status: Int, name: () -> String): Boolean =
        ownerId == groupId && id !in pendingDeletionIds &&
            !(hideFailed && NodeNameSearch.isFailed(status)) &&
            (blockedKeywords.isEmpty() || !NodeNameSearch.hidden(name(), blockedKeywords))

    fun <T : Any> rows(
        byGroup: (Long) -> List<T>,
        byIds: (List<Long>) -> List<T>,
        idOf: (T) -> Long,
        visible: (T) -> Boolean,
    ): List<T> {
        val ids = searchMatches?.asList() ?: return byGroup(groupId).filter(visible)
        return buildList {
            for (start in ids.indices step 128) {
                val page = ids.subList(start, minOf(start + 128, ids.size))
                val rows = byIds(page).asSequence().filter(visible).associateBy(idOf)
                page.mapNotNullTo(this) { rows[it] }
            }
        }
    }
}

/** Stable-ID commands for the tab being held, never DataStore.currentGroup(). */
internal class ConfigurationGroupActions(private val host: ConfigurationFragment) {
    private enum class ExportFormat(val extension: String) { LINKS("TXT"), YAML("yaml") }
    private data class PendingExport(
        val groupId: Long, val format: ExportFormat,
        val selection: GroupExportSelection? = null, val yamlRevision: Long = 0L,
    )

    private var pendingExport: PendingExport? = null
    private var preparedYaml: String? = null
    private val busy = mutableSetOf<Long>()
    private var undo: DurableUndoSnackbar? = null
    private val file = host.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        onDocument(it, ExportFormat.LINKS)
    }
    private val yamlFile = host.registerForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) {
        onDocument(it, ExportFormat.YAML)
    }

    private fun onDocument(uri: Uri?, format: ExportFormat) {
        val pending = pendingExport?.takeIf { it.format == format } ?: return
        val prepared = preparedYaml
        pendingExport = null
        preparedYaml = null
        if (uri == null) return
        launchExport {
            if (format == ExportFormat.LINKS) {
                writeDocument(uri) { writer ->
                    nodeLinks(profiles(checkNotNull(pending.selection))).forEachIndexed { index, link ->
                        if (index > 0) writer.append('\n')
                        writer.write(link)
                    }
                }
            } else {
                // On recreation only restore metadata, never YAML or credentials in Bundle.
                val yaml = prepared ?: buildYaml(pending.groupId)?.takeIf {
                    it.first == pending.yamlRevision
                }?.second ?: error("Original YAML source is no longer available")
                writeYaml(uri, yaml)
            }
        }
    }

    fun restoreState(state: Bundle?) {
        state ?: return
        val id = state.getLong("native.group.export").takeIf { it > 0L } ?: return
        val format = if (state.getBoolean("native.group.export.yaml")) ExportFormat.YAML else ExportFormat.LINKS
        if (format == ExportFormat.YAML) {
            pendingExport = PendingExport(id, format, yamlRevision = state.getLong("native.group.export.yamlRevision"))
            return
        }
        val keywords = state.getStringArrayList("native.group.export.blocked") ?: return
        val selection = GroupExportSelection(
            id, state.getLongArray("native.group.export.matches"),
            state.getLongArray("native.group.export.pendingDeletion")?.toSet().orEmpty(),
            state.getBoolean("native.group.export.hideFailed"), keywords,
        )
        pendingExport = PendingExport(selection.groupId, format, selection)
    }

    fun saveState(state: Bundle) {
        pendingExport?.let {
            state.putLong("native.group.export", it.groupId)
            state.putBoolean("native.group.export.yaml", it.format == ExportFormat.YAML)
            state.putLong("native.group.export.yamlRevision", it.yamlRevision)
            val selection = it.selection ?: return@let
            state.putLongArray("native.group.export.matches", selection.searchMatches)
            state.putLongArray("native.group.export.pendingDeletion", selection.pendingDeletionIds.toLongArray())
            state.putBoolean("native.group.export.hideFailed", selection.hideFailed)
            state.putStringArrayList("native.group.export.blocked", ArrayList(selection.blockedKeywords))
        }
    }
    fun bindUndo() {
        val activity = host.activity as? MainActivity ?: return
        undo = DurableUndoSnackbar(activity, host.viewLifecycleOwner)
    }

    fun close() {
        undo?.dismiss()
        undo = null
    }

    private fun launchExport(block: suspend () -> Unit) = host.lifecycleScope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Conversion and I/O exceptions may contain node addresses or credentials.
            if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_err).show()
        }
    }

    private fun profiles(selection: GroupExportSelection): List<ProxyEntity> {
        val id = selection.groupId
        check(SagerDatabase.groupDao.getById(id) != null)
        val dao = SagerDatabase.proxyDao
        val rows = selection.rows(dao::getByGroup, dao::getEntities, ProxyEntity::id) { row ->
            selection.includes(row.id, row.groupId, row.status, row::displayName)
        }
        return GroupExportOrder.sort(host.requireContext().applicationContext, id, rows)
    }

    private fun nodeLinks(rows: List<ProxyEntity>): Sequence<String> =
        rows.asSequence().map { it.toStdLink(compact = true) }.filter(String::isNotBlank)

    internal fun hasRawYaml(groupId: Long): Boolean =
        SubscriptionConfigStore.read(groupId)?.rawYamlForExport() != null

    /** Returns only the exact YAML source retained at import time. */
    private suspend fun buildYaml(groupId: Long): Pair<Long, String>? = withContext(Dispatchers.IO) {
        val source = SubscriptionConfigStore.read(groupId) ?: return@withContext null
        source.rawYamlForExport()?.let { source.updatedAtMs to it }
    }

    fun toClipboard(name: String, selection: GroupExportSelection) { launchExport {
        val text = withContext(Dispatchers.IO) {
            // Count the eligible rows for filtered/search exports, not the whole group or global result.
            if (!selection.hasRowRestrictions &&
                !GroupClipboardExport.canEncode(SagerDatabase.proxyDao.countByGroup(selection.groupId))) {
                return@withContext null
            }
            val rows = profiles(selection)
            GroupClipboardExport.payloadOrNull(rows.size.toLong()) { nodeLinks(rows).joinToString("\n") }
        }
        if (text?.isEmpty() == true) {
            host.snackbar(R.string.group_export_yaml_empty).show()
            return@launchExport
        }
        GroupClipboardExport.deliver(text, openFile = { openDocument(name, PendingExport(selection.groupId, ExportFormat.LINKS, selection)) }) { payload ->
            if (host.isAdded && host.view != null) {
                check(SagerNet.trySetPrimaryClip(payload))
                host.snackbar(R.string.action_export_msg).show()
            }
        }
    } }

    fun toFile(name: String, selection: GroupExportSelection) { launchExport {
        val empty = withContext(Dispatchers.IO) {
            if (selection.hasRowRestrictions) profiles(selection).isEmpty()
            else SagerDatabase.proxyDao.countByGroup(selection.groupId) == 0L
        }
        if (empty) {
            host.snackbar(R.string.group_export_yaml_empty).show()
            return@launchExport
        }
        openDocument(name, PendingExport(selection.groupId, ExportFormat.LINKS, selection))
    } }

    fun toYaml(name: String, groupId: Long) { launchExport {
        if (pendingExport != null) return@launchExport
        val (revision, yaml) = buildYaml(groupId) ?: return@launchExport
        openDocument(name, PendingExport(groupId, ExportFormat.YAML, yamlRevision = revision), yaml)
    } }

    private fun openDocument(
        name: String, request: PendingExport, yaml: String? = null,
    ) {
        if (pendingExport != null || !host.isAdded || host.view == null) return
        pendingExport = request
        val format = request.format
        preparedYaml = yaml
        val filename = groupExportFileName(name, format.extension)
        try { (if (format == ExportFormat.YAML) yamlFile else file).launch(filename) }
        catch (e: Exception) { pendingExport = null; preparedYaml = null; throw e }
    }

    private suspend fun writeYaml(uri: Uri, yaml: String) {
        writeDocument(uri) { it.write(yaml) }
    }

    private suspend fun writeDocument(uri: Uri, render: (Writer) -> Unit) {
        val resolver = host.requireContext().applicationContext.contentResolver
        withContext(Dispatchers.IO) {
            checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use(render)
        }
        if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_msg).show()
    }
    fun openGroup(id: Long) {
        (host.activity as? MainActivity)?.openGroupAt(id)
    }
    fun clear(group: ProxyGroup) {
        MaterialAlertDialogBuilder(host.requireContext()).setTitle(R.string.confirm)
            .setMessage(R.string.clear_profiles_message)
            .setPositiveButton(R.string.yes) { _, _ -> host.stageGroupClear(group.id) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    fun delete(group: ProxyGroup) {
        if (!busy.add(group.id)) return
        host.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val batch = GroupManager.deleteGroupUndoable(group.id)
                if (batch == null) {
                    host.snackbar(R.string.durable_delete_unavailable).show()
                    return@launch
                }
                val message = host.getString(R.string.native_group_deleted, group.displayName())
                if (host.isHidden || !host.isResumed) return@launch
                if (undo == null) bindUndo()
                // DurableDeleteManager dispatches groupRestored or postReload after committing undo.
                undo?.show(batch, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                if (host.view != null) host.snackbar(R.string.durable_delete_unavailable).show()
            } finally { busy.remove(group.id) }
        }
    }
}
