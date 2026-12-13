package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select as selectReady
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Selects a whole response for a refresh; never borrows nodes, DNS or headers from another UA. */
internal object SubscriptionRefreshSelector {
    class Response(val body: String, val userInfo: String, val title: String, val disposition: String)
    class Parsed<N>(val nodes: List<N>, val clashRoot: Map<*, *>? = null)
    class Snapshot<N>(
        val userAgent: String, val response: Response, val nodes: List<N>, val adoptedDns: List<String>,
        val sidebands: GroupYamlSidebands,
    )
    private class Candidate<N>(val snapshot: Snapshot<N>, val rank: Int) {
        val isYaml get() = rank > 0
        val completeYaml get() = rank >= COMPLETE_YAML_RANK
    }
    private const val COMPLETE_YAML_RANK = 4
    class MissingRequiredDns : Exception()
    enum class Stage { DOWNLOAD, PARSE, EMPTY }

    suspend fun <N> select(
        userAgentWaves: List<List<String>>, autoAdoptDns: Boolean, requireAdoptedDns: Boolean,
        fetch: suspend (userAgent: String, remainingMillis: Long) -> Response,
        parse: suspend (String) -> Parsed<N>, addresses: (N) -> Iterable<String>,
        onFailure: (Stage) -> Unit, timeSource: TimeSource = TimeSource.Monotonic,
    ): Snapshot<N>? {
        val waves = userAgentWaves.filter { it.isNotEmpty() }
        val deadline = timeSource.markNow() + 10.seconds
        var fallback: Snapshot<N>? = null
        var validNodesWithoutDns = false
        val visitedBodies = hashSetOf<ByteBuffer>()
        val digest = MessageDigest.getInstance("SHA-256")

        suspend fun download(ua: String, waveDeadline: TimeMark): Response? {
            currentCoroutineContext().ensureActive()
            val remaining = (-waveDeadline.elapsedNow()).inWholeMilliseconds
            if (remaining <= 0) return null
            return try {
                // Include the response body, not just the headers. User cancellation is
                // distinct from this local timeout and must escape to the group updater.
                withTimeoutOrNull(remaining) {
                    val requestBudget = (-waveDeadline.elapsedNow()).inWholeMilliseconds
                    if (requestBudget <= 0) null
                    else fetch(ua, requestBudget).takeUnless { waveDeadline.hasPassedNow() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
        }

        suspend fun consider(ua: String, response: Response, waveDeadline: TimeMark): Candidate<N>? {
            val remaining = (-waveDeadline.elapsedNow()).inWholeMilliseconds
            if (remaining <= 0) {
                onFailure(Stage.PARSE)
                return null
            }
            return try {
                val candidate = withTimeoutOrNull(remaining) {
                    val parsed = parse(response.body)
                    currentCoroutineContext().ensureActive()
                    if (waveDeadline.hasPassedNow()) return@withTimeoutOrNull null
                    if (parsed.nodes.isEmpty()) {
                        return@withTimeoutOrNull Candidate(
                            Snapshot(ua, response, parsed.nodes, emptyList(), GroupYamlSidebands.Empty), 0,
                        )
                    }
                    val policy = ClashDnsCandidates.snapshotPolicy(
                        response.body, parsed.nodes.flatMap(addresses).distinct(), parsed.clashRoot,
                    )
                    val dns = if (autoAdoptDns) policy.auto else emptyList()
                    currentCoroutineContext().ensureActive()
                    if (waveDeadline.hasPassedNow()) return@withTimeoutOrNull null
                    // The node parser must have accepted the Clash document itself. Non-Clash
                    // formats cannot win the YAML preference just because they yielded nodes.
                    val isYaml = parsed.clashRoot?.get("proxies") is List<*>
                    val rank = when {
                        !isYaml -> 0
                        policy.wholeClash || policy.scopedDns -> COMPLETE_YAML_RANK
                        policy.nodeHosts -> 3
                        policy.hasSourceSidebands -> 2
                        else -> 1
                    }
                    Candidate(Snapshot(ua, response, parsed.nodes, dns, policy.sidebands), rank)
                }
                currentCoroutineContext().ensureActive()
                when {
                    candidate == null -> onFailure(Stage.PARSE)
                    candidate.snapshot.nodes.isEmpty() -> onFailure(Stage.EMPTY)
                    requireAdoptedDns && candidate.snapshot.adoptedDns.isEmpty() -> validNodesWithoutDns = true
                    else -> return candidate
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                onFailure(Stage.PARSE)
                null
            }
        }

        for ((index, wave) in waves.withIndex()) {
            if (deadline.hasPassedNow()) break
            // With two enabled waves, give the first up to half of the common budget so a
            // stalled body cannot consume the entire window before wave two even starts.
            val waveDeadline = if (index == 0 && waves.size > 1) deadline - 5.seconds else deadline
            val winner = coroutineScope {
                val pending = wave.mapIndexed { slot, ua ->
                    slot to async(start = CoroutineStart.UNDISPATCHED) { download(ua, waveDeadline) }
                }.toMap().toMutableMap()
                var best: Candidate<N>? = null
                var bestSlot = Int.MAX_VALUE
                try {
                    while (pending.isNotEmpty()) {
                        // Parse ready bodies even if their earlier sibling is still downloading.
                        // Equal-quality results are still resolved in original slot order.
                        val (slot, response) = selectReady {
                            pending.forEach { (slot, download) -> download.onAwait { slot to it } }
                        }
                        pending.remove(slot)
                        currentCoroutineContext().ensureActive()
                        if (response == null) {
                            onFailure(Stage.DOWNLOAD)
                            continue
                        }
                        val currentBest = best
                        val candidate = if (currentBest != null && response.body == currentBest.snapshot.response.body) {
                            // The parse is identical; keep the actual selected request's headers.
                            val previous = currentBest.snapshot
                            Candidate(Snapshot(wave[slot], response, previous.nodes, previous.adoptedDns,
                                previous.sidebands), currentBest.rank)
                        } else {
                            // Remember only fingerprints for rejected bodies, not their full payloads.
                            val fingerprint = ByteBuffer.wrap(digest.digest(response.body.encodeToByteArray()))
                            if (fingerprint in visitedBodies) null else {
                                val result = consider(wave[slot], response, waveDeadline)
                                // If the first wave ran out of time to parse, allow the second
                                // wave to retry an identical body with its remaining budget.
                                if (!waveDeadline.hasPassedNow()) visitedBodies.add(fingerprint)
                                result
                            }
                        }
                        if (candidate != null && (currentBest == null || candidate.rank > currentBest.rank ||
                                candidate.rank == currentBest.rank && slot < bestSlot)) {
                            best = candidate
                            bestSlot = slot
                        }
                        if (best?.completeYaml == true && pending.keys.none { it < bestSlot }) break
                    }
                    best
                } finally {
                    pending.values.forEach { it.cancel() }
                }
            }
            currentCoroutineContext().ensureActive()
            if (winner?.isYaml == true) return winner.snapshot
            if (fallback == null) fallback = winner?.snapshot
        }
        currentCoroutineContext().ensureActive()
        if (validNodesWithoutDns && fallback == null) throw MissingRequiredDns()
        return fallback
    }
}
