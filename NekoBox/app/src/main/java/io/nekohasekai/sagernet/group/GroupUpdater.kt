package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet6Address
import java.net.InetAddress
import java.util.*
import java.util.concurrent.atomic.AtomicInteger

@Suppress("EXPERIMENTAL_API_USAGE")
abstract class GroupUpdater {

    abstract suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean,
        forceProxy: Boolean,
    )

    data class Progress(
        var max: Int
    ) {
        var progress by AtomicInteger()
    }

    /**
     * Resolves profile hostnames to IP literals using structured concurrency, honoring
     * [groupDns] when configured and filtering out FakeIP/sinkhole answers.
     */
    protected suspend fun forceResolve(
        profiles: List<AbstractBean>,
        groupId: Long?,
        groupDns: List<String> = emptyList(),
    ) {
        val ipv6Mode = DataStore.ipv6Mode
        val lookupPool = newFixedThreadPoolContext(5, "DNS Lookup")
        try {
            val progress = Progress(profiles.size)
            if (groupId != null) {
                GroupUpdater.progress[groupId] = progress
                GroupManager.postReload(groupId)
            }
            val ipv6First = ipv6Mode >= IPv6Mode.PREFER

            coroutineScope {
                val lookupJobs = mutableListOf<Job>()
                for (profile in profiles) {
                    when (profile) {
                        // SNI rewrite unsupported
                        is NaiveBean -> continue
                    }

                    val serverAddress = profile.serverAddress
                    if (serverAddress.isNullOrBlank() || serverAddress.isIpAddress()) continue

                    lookupJobs.add(launch(lookupPool) {
                        try {
                            val resolvedAddresses = if (groupDns.isNotEmpty()) {
                                val resolved = io.nekohasekai.sagernet.ipinfo.IpInfoStore.resolveEntry(
                                    serverAddress,
                                    groupDns,
                                )
                                listOfNotNull(resolved?.let { InetAddress.getByName(it) })
                            } else {
                                val underlyingNetwork = SagerNet.underlyingNetwork
                                val raw = if (
                                    underlyingNetwork != null &&
                                    DataStore.enableFakeDns &&
                                    DataStore.serviceState.started &&
                                    DataStore.serviceMode == Key.MODE_VPN
                                ) {
                                    underlyingNetwork.getAllByName(serverAddress).filterNotNull()
                                } else {
                                    InetAddress.getAllByName(serverAddress).filterNotNull()
                                }
                                raw.filter { addr ->
                                    addr.hostAddress?.let(io.nekohasekai.sagernet.ipinfo.IpInfoStore::isUsableEntryIp) == true
                                }
                            }
                            if (resolvedAddresses.isEmpty()) error("empty response")
                            rewriteAddress(profile, resolvedAddresses, ipv6First)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logs.d("Lookup ${profile.serverAddress} failed: ${e.readableMessage}", e)
                        }
                        if (groupId != null) {
                            progress.progress++
                            GroupManager.postReload(groupId)
                        }
                    })
                }
                lookupJobs.joinAll()
            }
        } finally {
            lookupPool.close()
        }
    }

    protected fun rewriteAddress(
        bean: AbstractBean, addresses: List<InetAddress>, ipv6First: Boolean
    ) {
        val address = addresses.sortedBy { (it is Inet6Address) xor ipv6First }[0].hostAddress
        val originalHost = bean.serverAddress.orEmpty()
        val hostWithPort = "$originalHost:${bean.serverPort}"

        with(bean) {
            when (this) {
                is HttpBean -> {
                    if (isTLS() && sni.isNullOrBlank()) sni = originalHost
                }
                is StandardV2RayBean -> {
                    if (security == "tls" && sni.isNullOrBlank()) sni = originalHost
                    if (host.isNullOrBlank()) {
                        host = when (type) {
                            "ws" -> hostWithPort
                            "httpupgrade" -> if (security == "tls") {
                                sni?.takeIf { it.isNotBlank() } ?: originalHost
                            } else {
                                hostWithPort
                            }
                            "http", "xhttp", "splithttp" -> originalHost
                            else -> host
                        }
                    }
                }
                is TrojanBean -> {
                    if (sni.isNullOrBlank()) sni = originalHost
                }
                is TrojanGoBean -> {
                    if (sni.isNullOrBlank()) sni = originalHost
                    if (type == "ws" && host.isNullOrBlank()) host = originalHost
                }
                is HysteriaBean -> {
                    if (sni.isNullOrBlank()) sni = originalHost
                }
                is io.nekohasekai.sagernet.fmt.tuic.TuicBean -> {
                    if (sni.isNullOrBlank()) sni = originalHost
                }
                is io.nekohasekai.sagernet.fmt.juicity.JuicityBean -> {
                    if (sni.isNullOrBlank()) sni = originalHost
                }
                is io.nekohasekai.sagernet.fmt.masque.MASQUEBean -> {
                    // Preserve empty SNI so Cloudflare WARP/MASQUE uses its default SNI.
                }
                is moe.matsuri.nb4a.proxy.anytls.AnyTLSBean -> {
                    if (sni.isNullOrBlank()) sni = originalHost
                }
                is moe.matsuri.nb4a.proxy.snell.SnellBean -> {
                    val mode = obfsMode?.trim()?.lowercase().orEmpty()
                    if (mode.isNotEmpty() && mode != "none" && obfsHost.isNullOrBlank()) {
                        obfsHost = originalHost
                    }
                }
            }

            bean.serverAddress = address
        }
    }

    enum class UpdateState { RUNNING, CANCELLING, FINISHING }

    companion object {

        val updating = Collections.synchronizedSet<Long>(mutableSetOf())
        val progress = Collections.synchronizedMap<Long, Progress>(mutableMapOf())

        private val runs = HashMap<Long, SubscriptionUpdateRun>()
        private val states = MutableStateFlow<Map<Long, UpdateState>>(emptyMap())
        /** Missing ID means idle. Non-refresh operations still use [updating] as a shared lock. */
        val updateStates = states.asStateFlow()

        fun isUpdateCancellable(groupId: Long): Boolean =
            updateStates.value[groupId] == UpdateState.RUNNING

        /** False if idle, already cancelling, or beyond the final cancellable checkpoint. */
        fun cancelUpdate(groupId: Long): Boolean {
            val run = synchronized(runs) { runs[groupId] } ?: return false
            return run.cancel { setState(groupId, run, UpdateState.CANCELLING) }
        }

        private fun setState(groupId: Long, run: SubscriptionUpdateRun, state: UpdateState) {
            synchronized(runs) {
                if (runs[groupId] === run) states.value = states.value + (groupId to state)
            }
        }

        private fun reserve(groupId: Long): SubscriptionUpdateRun? = synchronized(runs) {
            if (!updating.add(groupId)) return@synchronized null
            SubscriptionUpdateRun().also { run ->
                runs[groupId] = run
                states.value = states.value + (groupId to UpdateState.RUNNING)
            }
        }

        fun startUpdate(proxyGroup: ProxyGroup, byUser: Boolean) {
            // Reserve before dispatch so a tap immediately after starting can cancel this run.
            val run = reserve(proxyGroup.id) ?: return
            runOnDefaultDispatcher { executeReserved(proxyGroup, byUser, run) }
        }

        suspend fun executeUpdate(requestedGroup: ProxyGroup, byUser: Boolean): Boolean {
            currentCoroutineContext().ensureActive()
            val run = reserve(requestedGroup.id) ?: return false
            return executeReserved(requestedGroup, byUser, run)
        }

        private suspend fun executeReserved(
            requestedGroup: ProxyGroup, byUser: Boolean, run: SubscriptionUpdateRun,
        ): Boolean {
            val groupId = requestedGroup.id
            try {
                return withContext(run) {
                    run.attach(coroutineContext.job)
                    ensureActive()
                    GroupManager.postReload(groupId)
                    val proxyGroup = SagerDatabase.groupDao.getById(groupId) ?: return@withContext false
                    val subscription = proxyGroup.subscription ?: return@withContext false
                    val serviceState = DataStore.serviceState
                    val connected = serviceState.connected
                    val userInterface = GroupManager.userInterface

                    if (!byUser && subscription.updateWhenConnectedOnly == true && !connected) {
                        return@withContext false
                    }
                    if (byUser && !connected && needsDisconnectedWarning(subscription.link, subscription.updateWhenConnectedOnly == true)) {
                        if (userInterface == null || !userInterface.confirm(app.getString(R.string.update_subscription_warning))) {
                            return@withContext false
                        }
                    }

                    // Pin one route for the whole refresh, including all alternate User-Agents.
                    // Connecting may already own mixedPort; never try it with a direct fallback.
                    val forceProxy = serviceState.started || DataStore.serviceState.started
                    try {
                        RawUpdater.doUpdate(proxyGroup, subscription, userInterface, byUser, forceProxy)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ensureActive()
                        // Cancellation and failure delivery race through the same decision point.
                        sealUpdate(groupId, coroutineContext)
                        Logs.w(e)
                        GroupManager.userInterface?.onUpdateFailure(requestedGroup, e.readableMessage)
                        return@withContext false
                    }
                    true
                }
            } catch (e: CancellationException) {
                // Card cancellation only cancels this attempt, not the WorkManager loop.
                currentCoroutineContext().ensureActive()
                return false
            } finally {
                withContext(NonCancellable) { finishUpdate(groupId, run) }
            }
        }

        internal fun sealUpdate(groupId: Long, context: kotlin.coroutines.CoroutineContext) {
            context.ensureActive()
            val run = context[SubscriptionUpdateRun] ?: return
            run.seal()
            setState(groupId, run, UpdateState.FINISHING)
        }

        internal fun needsDisconnectedWarning(link: String?, connectedOnly: Boolean): Boolean =
            connectedOnly || link?.trim()?.startsWith("http://", ignoreCase = true) == true

        private suspend fun finishUpdate(groupId: Long, run: SubscriptionUpdateRun) {
            synchronized(runs) {
                if (runs[groupId] !== run) return
                progress.remove(groupId)
                updating.remove(groupId)
                runs.remove(groupId)
                states.value = states.value - groupId
            }
            GroupManager.postUpdate(groupId)
        }

    }

}
