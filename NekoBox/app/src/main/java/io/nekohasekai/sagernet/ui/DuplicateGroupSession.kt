package io.nekohasekai.sagernet.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.nekohasekai.sagernet.database.DeleteUndoBatch
import io.nekohasekai.sagernet.database.DurableDeleteManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Match
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only scan summaries live here; none of the scanned groups/profiles are put in saved state. */
internal class DuplicateGroupSession : ViewModel() {
    sealed interface Result {
        data object NotScanned : Result
        data object Scanning : Result
        data object Failed : Result
        data class Ready(val matches: List<Match>) : Result
    }

    data class Browse(val match: Match, val groupId: Long, val previousGroupId: Long)
    data class Anchor(val position: Int, val offset: Int)
    data class State(
        val result: Result = Result.NotScanned,
        val showResults: Boolean = false,
        val browse: Browse? = null,
        val detail: Match? = null,
        val deleting: Boolean = false,
        val refreshing: Boolean = false,
    )

    sealed interface DeleteEvent {
        data class Removed(val batch: DeleteUndoBatch) : DeleteEvent
        data object Unavailable : DeleteEvent
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private val pendingDeleteEvents = Channel<DeleteEvent>(Channel.BUFFERED)
    val deleteEvents = pendingDeleteEvents.receiveAsFlow()
    // Undo restores a whole transaction before sending one callback per member.
    private val removedBatches = mutableListOf<Set<Long>>()
    var anchor: Anchor? = null
    var pendingResultReturn = false
        private set
    private var scan: Job? = null
    private var undoNeedsRescan = false

    fun open() {
        val current = state.value
        if (current.browse != null || current.showResults || current.deleting || pendingResultReturn) return
        rescan()
    }

    fun rescan() {
        val current = state.value
        if (scan?.isActive == true || current.browse != null || current.deleting || pendingResultReturn) return
        val inPlace = undoNeedsRescan && current.showResults && current.result is Result.Ready
        undoNeedsRescan = false
        if (inPlace) {
            // Diff the committed restore against the reviewed list; Scanning would clear it.
            mutableState.value = current.copy(refreshing = true)
        } else {
            anchor = null
            mutableState.value = current.copy(result = Result.Scanning, showResults = true, detail = null)
        }
        scan = viewModelScope.launch {
            val startedAt = SystemClock.uptimeMillis()
            val next = try {
                val matches = withContext(Dispatchers.IO) {
                    val groups = SagerDatabase.groupDao.allGroups()
                    DuplicateGroupScanner.scan(groups, SagerDatabase.proxyDao::getByGroup)
                }
                Result.Ready(matches)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A database/decoder exception may contain private profile fields.
                Result.Failed
            }
            // Let the centered status appear even when the local DAO returns immediately.
            if (!inPlace) delay((SCAN_STATUS_MS - (SystemClock.uptimeMillis() - startedAt)).coerceAtLeast(0L))
            scan = null
            mutableState.value = state.value.copy(result = next, refreshing = false)
            if (undoNeedsRescan) rescan()
        }
    }

    fun dismissResults() {
        val current = state.value
        if (!current.showResults || current.deleting) return
        scan?.cancel()
        scan = null
        anchor = null
        undoNeedsRescan = false
        mutableState.value = current.copy(result = Result.NotScanned, showResults = false, detail = null, refreshing = false)
    }

    fun openDetail(match: Match) {
        val current = state.value
        if (!current.showResults || current.deleting || current.refreshing || current.detail != null ||
            !resultContains(match, match.primary.id)) return
        mutableState.value = current.copy(detail = match)
    }

    fun closeDetail() {
        val current = state.value
        if (!current.showResults || current.detail == null) return
        mutableState.value = current.copy(detail = null)
        if (undoNeedsRescan) rescan()
    }

    fun resultContains(match: Match, id: Long): Boolean =
        (state.value.result as? Result.Ready)?.matches?.any { it === match } == true &&
            (match.primary.id == id || match.duplicates.any { it.id == id })

    fun beginBrowse(match: Match, id: Long, previousGroupId: Long): Boolean {
        val current = state.value
        if (!canBrowse(match, id)) return false
        mutableState.value = current.copy(
            showResults = false,
            browse = Browse(match, id, current.browse?.previousGroupId ?: previousGroupId),
        )
        return true
    }

    fun canBrowse(match: Match, id: Long): Boolean = resultContains(match, id) &&
        state.value.let { !it.deleting && it.detail === match && (it.showResults || it.browse?.match === match) }

    fun finishBrowse(returnToResults: Boolean): Browse? {
        val current = state.value
        if (current.browse == null) {
            if (!returnToResults && pendingResultReturn) {
                pendingResultReturn = false
                mutableState.value = current.copy(detail = null, showResults = false)
            }
            return null
        }
        pendingResultReturn = returnToResults
        mutableState.value = current.copy(browse = null, showResults = false,
            detail = current.detail.takeIf { returnToResults })
        return current.browse
    }

    fun resumeResults() {
        if (!pendingResultReturn) return
        pendingResultReturn = false
        mutableState.value = state.value.copy(showResults = true)
    }

    /** Keep the reviewed objects unchanged until the backend validates and commits the batch. */
    fun delete(expected: List<Match>) {
        val current = state.value
        val ready = current.result as? Result.Ready ?: return
        if (!current.showResults || current.detail != null || current.deleting || current.refreshing || expected.isEmpty() ||
            expected.any { candidate -> ready.matches.none { it === candidate } }) return
        mutableState.value = current.copy(deleting = true)
        viewModelScope.launch {
            val batch = try {
                DurableDeleteManager.removeDuplicateGroups(expected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val latest = state.value
            if (batch != null) {
                removedBatches += expected.flatMap { it.duplicates }.mapTo(mutableSetOf()) { it.id }
                val kept = ready.matches.filterNot { candidate -> expected.any { it === candidate } }
                mutableState.value = latest.copy(result = Result.Ready(kept), deleting = false)
                pendingDeleteEvents.send(DeleteEvent.Removed(batch))
            } else {
                mutableState.value = latest.copy(deleting = false)
                pendingDeleteEvents.send(DeleteEvent.Unavailable)
            }
            if (undoNeedsRescan) rescan()
        }
    }

    /** Durable undo notifies GroupManager for every restored group. Refresh the active review once. */
    fun groupRestored(id: Long) {
        if (!removedBatches.removeAll { id in it }) return
        val current = state.value
        undoNeedsRescan = true
        if (current.showResults && current.detail == null && !current.deleting) rescan()
    }

    private companion object {
        const val SCAN_STATUS_MS = 260L
    }
}
