package io.nekohasekai.sagernet.ui

import android.content.Context
import android.net.Uri
import io.nekohasekai.sagernet.GroupOrder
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
import io.nekohasekai.sagernet.template.BuiltInTemplates
import io.nekohasekai.sagernet.widget.DurableUndoSnackbar
import kotlinx.coroutines.*
import java.io.Writer
import java.io.File
import java.util.UUID

/** A null search snapshot means all group candidates, not an unfiltered export. */
internal class GroupExportSelection(
    val groupId: Long,
    val searchMatches: LongArray?,
    val pendingDeletionIds: Set<Long>,
    val hideFailed: Boolean,
    val blockedKeywords: List<String>,
    val orderedIds: LongArray? = null,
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
        val ids = (searchMatches ?: orderedIds)?.asList() ?: return byGroup(groupId).filter(visible)
        return buildList {
            for (start in ids.indices step 128) {
                val page = ids.subList(start, minOf(start + 128, ids.size))
                val rows = byIds(page).asSequence().filter(visible).associateBy(idOf)
                page.mapNotNullTo(this) { rows[it] }
            }
        }
    }
}

internal fun orderedGroupExportRows(context: Context, group: ProxyGroup, rows: List<ProxyEntity>): List<ProxyEntity> {
    if (templateGroups.order(group.order) != GroupOrder.CUSTOM) return rows
    val key = BuiltInTemplates.ordering(context.applicationContext)
    val byId = rows.associateBy { it.id }
    return BuiltInTemplates.orderedIds(rows.map { it.id to key(it.displayName(), it.displayType()) })
        .mapNotNull(byId::get)
}

/** Stable-ID commands for the tab being held, never DataStore.currentGroup(). */
internal class ConfigurationGroupActions(private val host: ConfigurationFragment) {
    private enum class ExportFormat(val extension: String) { LINKS("TXT"), YAML("yaml") }
    private data class PendingExport(val selection: GroupExportSelection, val format: ExportFormat, val snapshot: String)

    private fun snapshotFile(name: String): File {
        require(name.matches(Regex("[0-9a-f-]{36}")))
        return File(host.requireContext().cacheDir, "group-export-$name")
    }

    private fun writeSnapshot(selection: GroupExportSelection): String {
        val name = UUID.randomUUID().toString()
        val file = snapshotFile(name)
        try {
            file.outputStream().buffered().let { java.io.DataOutputStream(it) }.use { out ->
                val ids = selection.searchMatches ?: selection.orderedIds
                out.writeInt(if (selection.searchMatches != null) 1 else if (ids != null) 2 else 0)
                out.writeInt(ids?.size ?: 0)
                ids?.forEach(out::writeLong)
                out.writeInt(selection.pendingDeletionIds.size)
                selection.pendingDeletionIds.forEach(out::writeLong)
            }
        } catch (e: Exception) { file.delete(); throw e }
        return name
    }

    private fun readSnapshot(name: String): Triple<LongArray?, LongArray?, Set<Long>> =
        java.io.DataInputStream(snapshotFile(name).inputStream().buffered()).use { input ->
            val kind = input.readInt()
            val count = input.readInt()
            val length = snapshotFile(name).length()
            require(kind in 0..2 && count >= 0 && (kind != 0 || count == 0))
            require(count.toLong() * 8L <= length - 12L)
            val ids = LongArray(count) { input.readLong() }
            val deletedCount = input.readInt()
            require(deletedCount >= 0 && (count.toLong() + deletedCount) * 8L == length - 12L)
            val deleted = HashSet<Long>()
            repeat(deletedCount) { deleted.add(input.readLong()) }
            Triple(if (kind == 1) ids else null, if (kind == 2) ids else null, deleted)
        }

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
        snapshotFile(pending.snapshot).delete()
        if (uri == null) return
        launchExport {
            if (format == ExportFormat.LINKS) {
                writeDocument(uri) { writer ->
                    nodeLinks(profiles(pending.selection)).forEachIndexed { index, link ->
                        if (index > 0) writer.append('\n')
                        writer.write(link)
                    }
                }
            } else {
                val yaml = prepared ?: originalYaml(pending.selection.groupId)
                    ?: return@launchExport
                writeYaml(uri, yaml)
            }
        }
    }

    fun restoreState(state: Bundle?) {
        state ?: return
        val id = state.getLong("native.group.export").takeIf { it > 0L } ?: return
        val format = if (state.getBoolean("native.group.export.yaml")) ExportFormat.YAML else ExportFormat.LINKS
        val keywords = state.getStringArrayList("native.group.export.blocked") ?: return
        val snapshot = state.getString("native.group.export.snapshot") ?: return
        val (matches, ordered, deleted) = try { readSnapshot(snapshot) } catch (_: Exception) { return }
        val selection = GroupExportSelection(
            id, matches, deleted,
            state.getBoolean("native.group.export.hideFailed"), keywords, ordered,
        )
        pendingExport = PendingExport(selection, format, snapshot)
    }

    fun saveState(state: Bundle) {
        pendingExport?.let {
            val selection = it.selection
            state.putLong("native.group.export", selection.groupId)
            state.putBoolean("native.group.export.yaml", it.format == ExportFormat.YAML)
            state.putString("native.group.export.snapshot", it.snapshot)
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
        try { NodeCardOrderStore.awaitPending(); block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Conversion and I/O exceptions may contain node addresses or credentials.
            if (host.isAdded && host.view != null) host.snackbar(R.string.action_export_err).show()
        }
    }

    private fun profiles(selection: GroupExportSelection): List<ProxyEntity> {
        val id = selection.groupId
        val group = checkNotNull(SagerDatabase.groupDao.getById(id))
        val dao = SagerDatabase.proxyDao
        val rows = selection.rows(dao::getByGroup, dao::getEntities, ProxyEntity::id) { row ->
            selection.includes(row.id, row.groupId, row.status, row::displayName)
        }
        return if (selection.searchMatches != null || selection.orderedIds != null) rows
        else orderedGroupExportRows(host.requireContext(), group, rows)
    }

    private suspend fun freeze(selection: GroupExportSelection): GroupExportSelection {
        if (selection.searchMatches != null || selection.orderedIds != null) return selection
        val ids = withContext(Dispatchers.IO) { profiles(selection).map { it.id }.toLongArray() }
        return GroupExportSelection(selection.groupId, null, selection.pendingDeletionIds,
            selection.hideFailed, selection.blockedKeywords, ids)
    }

    private fun nodeLinks(rows: List<ProxyEntity>): Sequence<String> =
        rows.asSequence().map { it.toStdLink(compact = true) }.filter(String::isNotBlank)

    /** Return only a YAML document that was actually imported or edited, never a generated one. */
    private suspend fun originalYaml(groupId: Long): String? = withContext(Dispatchers.IO) {
        SubscriptionConfigStore.read(groupId)?.content?.let(GroupConfigSource::storedYaml)
    }

    suspend fun hasOriginalYaml(groupId: Long): Boolean = originalYaml(groupId) != null

    fun toClipboard(name: String, input: GroupExportSelection) { launchExport {
        val selection = freeze(input)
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
        GroupClipboardExport.deliver(text, openFile = { openDocument(name, ExportFormat.LINKS, selection) }) { payload ->
            if (host.isAdded && host.view != null) {
                check(SagerNet.trySetPrimaryClip(payload))
                host.snackbar(R.string.action_export_msg).show()
            }
        }
    } }

    fun toFile(name: String, input: GroupExportSelection) { launchExport {
        val selection = freeze(input)
        val empty = withContext(Dispatchers.IO) {
            if (selection.hasRowRestrictions) profiles(selection).isEmpty()
            else SagerDatabase.proxyDao.countByGroup(selection.groupId) == 0L
        }
        if (empty) {
            host.snackbar(R.string.group_export_yaml_empty).show()
            return@launchExport
        }
        openDocument(name, ExportFormat.LINKS, selection)
    } }

    fun toYaml(name: String, groupId: Long) { launchExport {
        if (pendingExport != null) return@launchExport
        val selection = GroupExportSelection(groupId, null, emptySet(), false, emptyList())
        val yaml = originalYaml(groupId) ?: return@launchExport
        openDocument(name, ExportFormat.YAML, selection, yaml)
    } }

    private fun openDocument(
        name: String, format: ExportFormat, selection: GroupExportSelection, yaml: String? = null,
    ) {
        if (pendingExport != null || !host.isAdded || host.view == null) return
        val snapshot = writeSnapshot(selection)
        pendingExport = PendingExport(selection, format, snapshot)
        preparedYaml = yaml
        val filename = groupExportFileName(name, format.extension)
        try { (if (format == ExportFormat.YAML) yamlFile else file).launch(filename) }
        catch (e: Exception) {
            snapshotFile(snapshot).delete()
            pendingExport = null; preparedYaml = null; throw e
        }
    }

    private suspend fun writeYaml(uri: Uri, document: String) {
        writeDocument(uri) { it.write(document) }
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
