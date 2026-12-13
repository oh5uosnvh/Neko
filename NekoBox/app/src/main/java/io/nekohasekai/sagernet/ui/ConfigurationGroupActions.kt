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
    private sealed interface PendingExport {
        data class Links(val selection: GroupExportSelection) : PendingExport
        data class OriginalYaml(val groupId: Long, val revision: Long) : PendingExport
    }

    private var pendingExport: PendingExport? = null
    private val busy = mutableSetOf<Long>()
    private var undo: DurableUndoSnackbar? = null
    private val file = host.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val pending = pendingExport as? PendingExport.Links ?: return@registerForActivityResult
        pendingExport = null
        if (uri != null) launchExport {
            writeDocument(uri) { writer ->
                nodeLinks(profiles(pending.selection)).forEachIndexed { index, link ->
                    if (index > 0) writer.append('\n')
                    writer.write(link)
                }
            }
        }
    }
    private val yamlFile = host.registerForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) { uri ->
        val pending = pendingExport as? PendingExport.OriginalYaml ?: return@registerForActivityResult
        pendingExport = null
        if (uri != null) launchExport {
            val original = withContext(Dispatchers.IO) {
                check(SagerDatabase.groupDao.getById(pending.groupId) != null)
                // Refuse to substitute a different source after refresh or picker recreation.
                val stored = SubscriptionConfigStore.read(pending.groupId)
                checkNotNull(stored?.takeIf { it.updatedAtMs == pending.revision }?.originalYaml)
            }
            writeDocument(uri) { it.write(original) }
        }
    }

    fun restoreState(state: Bundle?) {
        state ?: return
        val id = state.getLong("native.group.export").takeIf { it > 0L } ?: return
        if (state.getBoolean("native.group.export.yaml")) {
            val revision = state.getLong("native.group.export.revision").takeIf { it > 0L } ?: return
            pendingExport = PendingExport.OriginalYaml(id, revision)
            return
        }
        val keywords = state.getStringArrayList("native.group.export.blocked") ?: return
        pendingExport = PendingExport.Links(GroupExportSelection(
            id, state.getLongArray("native.group.export.matches"),
            state.getLongArray("native.group.export.pendingDeletion")?.toSet().orEmpty(),
            state.getBoolean("native.group.export.hideFailed"), keywords,
        ))
    }

    fun saveState(state: Bundle) {
        when (val pending = pendingExport) {
            is PendingExport.OriginalYaml -> {
                state.putLong("native.group.export", pending.groupId)
                state.putBoolean("native.group.export.yaml", true)
                state.putLong("native.group.export.revision", pending.revision)
            }
            is PendingExport.Links -> {
                val selection = pending.selection
                state.putLong("native.group.export", selection.groupId)
                state.putLongArray("native.group.export.matches", selection.searchMatches)
                state.putLongArray("native.group.export.pendingDeletion", selection.pendingDeletionIds.toLongArray())
                state.putBoolean("native.group.export.hideFailed", selection.hideFailed)
                state.putStringArrayList("native.group.export.blocked", ArrayList(selection.blockedKeywords))
            }
            null -> Unit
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
            // I/O exceptions may contain node addresses or credentials.
            if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_err).show()
        }
    }

    private fun profiles(selection: GroupExportSelection): List<ProxyEntity> {
        val id = selection.groupId
        check(SagerDatabase.groupDao.getById(id) != null)
        val dao = SagerDatabase.proxyDao
        return selection.rows(dao::getByGroup, dao::getEntities, ProxyEntity::id) { row ->
            selection.includes(row.id, row.groupId, row.status, row::displayName)
        }
    }

    private fun nodeLinks(rows: List<ProxyEntity>): Sequence<String> =
        rows.asSequence().map { it.toStdLink(compact = true) }.filter(String::isNotBlank)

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
        GroupClipboardExport.deliver(text, openFile = { openLinkDocument(name, selection) }) { payload ->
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
        openLinkDocument(name, selection)
    } }

    fun toOriginalYaml(name: String, groupId: Long, revision: Long) { launchExport {
        openDocument(PendingExport.OriginalYaml(groupId, revision)) {
            yamlFile.launch(groupExportFileName(name, "yaml"))
        }
    } }

    private fun openLinkDocument(name: String, selection: GroupExportSelection) {
        openDocument(PendingExport.Links(selection)) { file.launch(groupExportFileName(name, "TXT")) }
    }

    private fun openDocument(pending: PendingExport, launchPicker: () -> Unit) {
        if (pendingExport != null || !host.isAdded || host.view == null) return
        pendingExport = pending
        try { launchPicker() }
        catch (e: Exception) { pendingExport = null; throw e }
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
