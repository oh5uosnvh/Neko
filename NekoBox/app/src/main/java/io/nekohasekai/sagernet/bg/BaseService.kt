package io.nekohasekai.sagernet.bg

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.*
import android.widget.Toast
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.BootReceiver
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ILatencyProbe
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.bg.proto.ControlProbeFailure
import io.nekohasekai.sagernet.bg.proto.latencyBlocking
import io.nekohasekai.sagernet.bg.proto.measureControlProbe
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager
import io.nekohasekai.sagernet.utils.DefaultNetworkListener
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libcore.Libcore
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.utils.Util
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

class BaseService {

    companion object {
        // Both Android services share the native main instance in :bg. Main thread only.
        private var coreOwner: Interface? = null
        private var coreCleanupFailed = false
        private const val EXTRA_RESTART_TICKET = "restart_ticket"
        private const val EXTRA_REASON = "reload_reason"
        private const val EXTRA_PROFILE_ID = "reload_profile_id"

        fun putReloadReason(intent: Intent, reason: ReloadReason): Intent = intent.apply {
            putExtra(EXTRA_REASON, reason.javaClass.simpleName)
            if (reason is ReloadReason.SelectorOnly) putExtra(EXTRA_PROFILE_ID, reason.profileId)
        }

        fun reloadReasonFrom(intent: Intent): ReloadReason = when (intent.getStringExtra(EXTRA_REASON)) {
            ReloadReason.SelectorOnly::class.java.simpleName ->
                ReloadReason.SelectorOnly(intent.getLongExtra(EXTRA_PROFILE_ID, 0L))
            ReloadReason.RouteModeChanged::class.java.simpleName -> ReloadReason.RouteModeChanged
            ReloadReason.DnsChanged::class.java.simpleName -> ReloadReason.DnsChanged
            ReloadReason.TunChanged::class.java.simpleName -> ReloadReason.TunChanged
            ReloadReason.ClashApiChanged::class.java.simpleName -> ReloadReason.ClashApiChanged
            else -> ReloadReason.CoreConfigChanged
        }
    }

    enum class State(
        val canStop: Boolean = false,
        val started: Boolean = false,
        val connected: Boolean = false,
    ) {
        /**
         * Idle state is only used by UI and will never be returned by BaseService.
         */
        Idle, Connecting(true, true, false), Connected(true, true, true), Stopping, Stopped,
    }

    interface ExpectedException

    class Data internal constructor(private val service: Interface) {
        @Volatile
        var state = State.Stopped

        val serviceMode: String get() = service.serviceMode
        val vpnEstablished: Boolean get() = state == State.Connected && service.vpnEstablished
        @Volatile var proxy: ProxyInstance? = null
        @Volatile internal var replacingCore = false
        @Volatile internal var runningProfileId = 0L
        internal val reloadMutex = Mutex()
        internal var reloadSerial = 0L
        internal var handoverJob: Job? = null
        var notification: ServiceNotification? = null

        val receiver = broadcastReceiver { ctx, intent ->
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> service.persistStats()
                Action.RELOAD -> service.reload(reloadReasonFrom(intent))
                // Action.SWITCH_WAKE_LOCK -> runOnDefaultDispatcher { service.switchWakeLock() }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        if (state == State.Connected) updateIdleState()
                    }
                }

                Action.RESET_UPSTREAM_CONNECTIONS -> serviceScope.launch {
                    val active = proxy?.takeIf { state.connected && !replacingCore && it.isInitialized() } ?: return@launch
                    val didReset = withContext(Dispatchers.IO) { active.box.resetConnections() }
                    if (!didReset || proxy !== active || !state.connected) return@launch
                    Util.collapseStatusBar(ctx)
                    Toast.makeText(ctx, "Reset upstream connections done", Toast.LENGTH_SHORT).show()
                }

                else -> service.stopRunner()
            }
        }
        internal var recovery: NetworkRecovery<android.net.Network>? = null
        internal var underlayNetwork: android.net.Network? = null
        internal var underlayName: String? = null
        internal var underlayListening = false

        @android.annotation.TargetApi(23)
        internal fun updateIdleState() {
            val active = proxy?.takeIf { it.isInitialized() } ?: return
            recovery?.idle(SagerNet.power.isDeviceIdleMode) { idle ->
                if (idle) active.box.sleep() else active.box.wake()
            }
        }

        var closeReceiverRegistered = false

        val binder = Binder(this)
        var connectingJob: Job? = null
        var stoppingJob: Job? = null
        var restartTicket: String? = null
        var pluginPool: GuardedProcessPool? = null

        fun finishStopped() {
            restartTicket = null
            pendingRestart = false
            val context = service as Service
            if (closeReceiverRegistered) {
                runCatching { context.unregisterReceiver(receiver) }.onFailure { Logs.w(it) }
                closeReceiverRegistered = false
            }
            notification?.destroy()
            notification = null
            if (!destroyed) context.stopSelf()
        }
        private val serviceJob = SupervisorJob()
        val serviceScope = CoroutineScope(serviceJob + Dispatchers.Main.immediate)
        internal val controlRoute = ControlProbeRoute()
        var generation = 0L
        @Volatile
        var pendingRestart = false
        @Volatile
        var destroyed = false

        /** Detach first, then join any in-flight native reset before closing/replacing the core. */
        internal fun detachNetwork(): Job? {
            val active = recovery
            recovery = null
            if (underlayListening) {
                underlayListening = false
                DefaultNetworkListener.stop(service)
                SagerNet.underlyingNetwork = null
            }
            underlayNetwork = null
            underlayName = null
            return active?.stop()
        }

        fun close() {
            destroyed = true
            pendingRestart = false
            if (state != State.Stopped && state != State.Stopping) service.stopRunner()
            val stopping = stoppingJob
            if (stopping != null) stopping.invokeOnCompletion { serviceJob.cancel() }
            else {
                finishStopped()
                detachNetwork()
                serviceJob.cancel()
            }
        }

        fun changeState(s: State, msg: String? = null) {
            if (state == s && msg == null) return
            state = s
            DataStore.serviceState = s
            binder.stateChanged(s, msg)
        }
    }

    class Binder(@Volatile private var data: Data? = null) : ISagerNetService.Stub(), CoroutineScope,
        AutoCloseable {
        val callbackIdMap = ConcurrentHashMap<IBinder, Int>()

        private val callbacks = object : RemoteCallbackList<ISagerNetServiceCallback>() {
            override fun onCallbackDied(callback: ISagerNetServiceCallback?, cookie: Any?) {
                super.onCallbackDied(callback, cookie)
                callback?.asBinder()?.let { callbackIdMap.remove(it) }
            }
        }

        override val coroutineContext = Dispatchers.Main.immediate + Job()

        override fun getState(): Int = (data?.state ?: State.Idle).ordinal
        override fun getProfileName(): String = data?.proxy?.displayProfileName ?: "Idle"
        override fun getServiceMode(): String = data?.serviceMode.orEmpty()
        override fun getServiceGeneration(): Long = data?.generation ?: 0L
        override fun isVpnEstablished(): Boolean = data?.vpnEstablished == true
        override fun isRestartPending(): Boolean = data?.pendingRestart == true

        override fun registerCallback(cb: ISagerNetServiceCallback, id: Int) {
            if (id == SagerConnection.CONNECTION_ID_RESTART_BG) {
                Runtime.getRuntime().exit(0)
                return
            }
            val binder = cb.asBinder()
            if (callbackIdMap.put(binder, id) == null) {
                callbacks.register(cb)
            }
        }

        private val broadcastMutex = Mutex()

        suspend fun broadcast(work: (ISagerNetServiceCallback) -> Unit) {
            broadcastMutex.withLock {
                val count = callbacks.beginBroadcast()
                try {
                    repeat(count) {
                        try {
                            work(callbacks.getBroadcastItem(it))
                        } catch (_: RemoteException) {
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    callbacks.finishBroadcast()
                }
            }
        }

        override fun unregisterCallback(cb: ISagerNetServiceCallback) {
            callbackIdMap.remove(cb.asBinder())
            callbacks.unregister(cb)
        }

        override fun queryExitReport(profileId: Long): ByteArray? {
            val session = data ?: return null
            val proxy = session.proxy ?: return null
            fun current() = profileId > 0 && session.state == State.Connected && !session.replacingCore && session.proxy === proxy &&
                DataStore.currentProfile == profileId && (session.serviceMode != Key.MODE_VPN || session.vpnEstablished)
            if (!current() || !proxy.isInitialized()) return null
            val generation = session.generation
            val payload = runBlocking {
                io.nekohasekai.sagernet.ipinfo.exitReportPayload { url, limit, timeout ->
                    if (!current() || session.generation != generation) return@exitReportPayload null
                    proxy.box.fetchHttpsJson(url, io.nekohasekai.sagernet.ipinfo.IpInfoStore.PROBE_USER_AGENT,
                        limit, timeout)?.decodeToString()
                }
            }
            return payload?.encodeToByteArray()?.takeIf { current() && session.generation == generation }
        }

        override fun getControlProbeSession(): Long {
            val active = data ?: return 0
            return active.controlRoute.session(DataStore.selectedProxy, active.state.connected,
                active.serviceMode != Key.MODE_VPN || active.vpnEstablished)
        }

        override fun createLatencyProbe(session: Long): ILatencyProbe {
            val data = data ?: error("core not started")
            val proxy = data.proxy
            if (session == 0L || session != getControlProbeSession() ||
                proxy == null || !proxy.isInitialized()
            ) {
                error("core not started")
            }
            val network = data.recovery?.probeNetwork ?: error("core not started")
            val box = proxy.box
            val url = DataStore.connectionTestUrlForGroup(proxy.profile.groupId)
            val timeout = DataStore.connectionTestTimeoutMs
            return object : ILatencyProbe.Stub() {
                private val waitJob = Job()
                override fun cancel() = waitJob.cancel()
                override fun measure(): Int {
                    val start = SystemClock.elapsedRealtime()
                    var probeMs = 0L
                    var attempts = 0
                    val result = try {
                        runBlocking(waitJob) {
                            if (session != getControlProbeSession()) return@runBlocking ControlProbeFailure.CANCELED.code
                            measureControlProbe(timeout, SystemClock::elapsedRealtime, network) { budget ->
                                if (session != getControlProbeSession()) return@measureControlProbe ControlProbeFailure.CANCELED.code
                                val cancellation = Libcore.newLatencyCancellation()
                                val probeStart = SystemClock.elapsedRealtime()
                                attempts++
                                try {
                                    latencyBlocking(cancellation::cancel) {
                                        val remaining = budget.remainingOrZero()
                                        if (remaining == 0) ControlProbeFailure.TIMEOUT.code
                                        else box.measureControlLatency(url, remaining, cancellation)
                                    }
                                } finally {
                                    probeMs += SystemClock.elapsedRealtime() - probeStart
                                }
                            }
                        }
                    } catch (_: CancellationException) {
                        ControlProbeFailure.CANCELED.code
                    }
                    val end = SystemClock.elapsedRealtime()
                    val outcome = ControlProbeFailure.fromResult(result)?.name ?: "OK"
                    Logs.i("Control latency result=$outcome budgetMs=$timeout readyMs=${end - start - probeMs} " +
                        "probeMs=$probeMs attempts=$attempts")
                    return result
                }
            }
        }

        fun stateChanged(s: State, msg: String?) = launch {
            val profileName = profileName
            broadcast { it.stateChanged(s.ordinal, profileName, msg) }
        }

        fun missingPlugin(pluginName: String) = launch {
            val profileName = profileName
            broadcast { it.missingPlugin(profileName, pluginName) }
        }

        override fun close() {
            callbackIdMap.clear()
            callbacks.kill()
            cancel()
            data = null
        }
    }

    interface Interface {
        val data: Data
        val tag: String
        val serviceMode: String
        val vpnEstablished: Boolean get() = false
        fun verifyStartup() {}
        fun invalidateStartup() {}
        fun createNotification(profileName: String): ServiceNotification

        fun onBind(intent: Intent): IBinder? =
            if (intent.action == Action.SERVICE) data.binder else null

        fun reload(reason: ReloadReason = ReloadReason.CoreConfigChanged) {
            if (DataStore.selectedProxy == 0L) {
                stopRunner(false, (this as Context).getString(R.string.profile_empty))
                return
            }
            val request = ++data.reloadSerial
            data.serviceScope.launch {
                data.reloadMutex.withLock { applyReload(reason, request) }
            }
        }

        private suspend fun applyReload(reason: ReloadReason, request: Long) {
            if (request != data.reloadSerial || data.destroyed || !data.state.canStop) return
            if (reason is ReloadReason.SelectorOnly && reason.profileId != DataStore.selectedProxy) return
            if (!ReloadDecision.requiresFullRebuild(reason) && reason is ReloadReason.SelectorOnly) {
                val proxy = data.proxy
                if (data.state == State.Connected && proxy != null && proxy.isInitialized()) {
                    val runningGroupId = proxy.config.selectorGroupId
                    if (runningGroupId >= 0L) {
                        val generation = data.generation
                        val targetSelectorGroupId = withContext(Dispatchers.IO) {
                            try {
                                SagerDatabase.proxyDao.getById(reason.profileId)?.let {
                                    ProxyInstance(it).apply { buildConfigTmp() }.lastSelectorGroupId
                                } ?: -1L
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Let normal startup report an invalid configuration instead of
                                // throwing from the selector shortcut on the service dispatcher.
                                -1L
                            }
                        }
                        // Stop or a newer selection won while the config was being built.
                        if (request != data.reloadSerial || generation != data.generation || reason.profileId != DataStore.selectedProxy) return
                        if (data.state == State.Connected && data.proxy === proxy && proxy.isInitialized() &&
                            ReloadDecision.shouldSelectOnly(
                                reason,
                                proxy.lastSelectorGroupId.toString(),
                                targetSelectorGroupId.toString()
                            )
                        ) {
                            val tag = proxy.config.profileTagMap[reason.profileId].orEmpty()
                            if (ReloadDecision.selectMember(tag) { proxy.box.selectOutbound(it) }) return
                        }
                    }
                }
            }
            if (this is VpnService && data.state == State.Connected && vpnEstablished &&
                DataStore.serviceMode == serviceMode && DataStore.enableGlobalHotSwitch
            ) {
                replaceVpnCore(request)
                return
            }
            val s = data.state
            when {
                // Coalesce configuration changes; never re-arm an explicit Stop.
                data.destroyed || s == State.Stopping || s == State.Stopped -> Unit
                s.canStop -> stopRunner(true)
                else -> Logs.w("Illegal state $s when invoking use")
            }
        }

        private suspend fun VpnService.replaceVpnCore(request: Long) {
            val session = data
            val old = session.proxy ?: return
            val targetId = DataStore.selectedProxy
            val activeId = session.runningProfileId.takeIf { it > 0 } ?: old.profile.id
            val generation = session.generation
            var candidate: ProxyInstance? = null
            var rollback: ProxyInstance? = null
            var nextPool: GuardedProcessPool? = null
            var swapped = false
            var cleanupUncertain = false
            val job = currentCoroutineContext()[Job]
            session.handoverJob = job
            fun current() = !session.destroyed && session.state == State.Connected &&
                generation == session.generation && vpnEstablished
            fun latest() = current() && DataStore.serviceMode == serviceMode && request == session.reloadSerial && targetId == DataStore.selectedProxy
            suspend fun dispose(instance: ProxyInstance?, pool: GuardedProcessPool?, handover: Boolean) {
                val stopped = pool?.requestStop()
                try {
                    withContext(Dispatchers.IO) {
                        if (handover) instance?.closeForHandover() else instance?.close()
                    }
                } catch (e: Exception) {
                    cleanupUncertain = true
                    throw e
                } finally {
                    stopped?.join()
                }
            }
            suspend fun launchPrepared(instance: ProxyInstance, restoring: Boolean) {
                nextPool = GuardedProcessPool {
                    if (session.proxy === instance && current()) {
                        stopRunner(false, Protocols.sanitizeErrorMessage(it.readableMessage))
                    }
                }.also { instance.processes = it }
                beginReplacement(instance.config, restoring)
                withContext(Dispatchers.IO) {
                    instance.loadPreparedCore()
                    instance.launchCoreForHandover()
                }
            }
            suspend fun publish(instance: ProxyInstance, id: Long, message: String? = null) {
                session.proxy = instance
                session.pluginPool = nextPool
                session.runningProfileId = id
                session.recovery = newNetworkRecovery(instance).also {
                    it.network(session.underlayNetwork, session.underlayName)
                }
                DataStore.currentProfile = id
                val ticket = session.controlRoute.begin(id)
                session.controlRoute.confirm(ticket)
                session.replacingCore = false
                if (Build.VERSION.SDK_INT >= 23) session.updateIdleState()
                session.recovery?.started()
                instance.startTrafficPolling()
                if (message != null && latest()) DataStore.selectedProxy = id
                session.changeState(State.Connected, message)
                runCatching {
                    session.binder.broadcast { it.cbSelectorUpdate(id) }
                    session.notification?.postNotificationTitle(instance.displayProfileName)
                }.onFailure { Logs.w(it) }
            }
            fun rejected(e: Exception): String = if (e is VpnService.IncompatiblePlan ||
                e.readableMessage.contains("NEKO_VPN_PLAN_CHANGED")
            ) getString(R.string.global_hot_switch_incompatible) else getString(
                R.string.global_hot_switch_failed, Protocols.sanitizeErrorMessage(e.readableMessage)
            )
            try {
                val next = withContext(Dispatchers.IO) {
                    val profile = requireNotNull(SagerDatabase.proxyDao.getById(targetId))
                    ProxyInstance(profile, this@replaceVpnCore)
                }.also { candidate = it }
                withContext(Dispatchers.IO) {
                    next.prepareReplacement()
                    // Only the gVisor Android reader has a synchronous detach fence.
                    if (!old.hasGvisorTun() || !next.hasGvisorTun() ||
                        old.tunInbound() != next.tunInbound()
                    ) throw VpnService.IncompatiblePlan()
                    checkReplacementSettings(next.config)
                }
                if (!latest()) return

                session.replacingCore = true
                session.controlRoute.begin(0L)
                val recovery = session.recovery
                session.recovery = null
                val reset = recovery?.stop()
                val oldPool = session.pluginPool
                swapped = true
                reset?.join()
                // Keep the old proxy published until its traffic snapshot is saved. Control
                // callers are fenced; after close, Stop can only see the retained VPN session.
                try { dispose(old, oldPool, true) } finally {
                    session.proxy = null
                    session.pluginPool = null
                }
                if (!current()) return
                launchPrepared(next, false)
                if (!current()) return
                // From here the service owns the instance, even if UI notifications suspend.
                confirmReplacement()
                candidate = null
                publish(next, targetId)
            } catch (failure: Exception) {
                Logs.w(failure)
                if (!swapped) {
                    if (latest()) {
                        DataStore.selectedProxy = activeId
                        session.changeState(State.Connected, rejected(failure))
                        session.binder.broadcast { it.cbSelectorUpdate(activeId) }
                    }
                    return
                }
                if (!current()) return
                if (!cleanupUncertain && session.proxy == null) {
                    try {
                        val failed = candidate
                        candidate = null
                        dispose(failed, nextPool, true)
                        nextPool = null
                        if (!current()) return
                        val restored = ProxyInstance(old.profile, this).also { rollback = it }
                        restored.displayProfileName = old.displayProfileName
                        withContext(Dispatchers.IO) { restored.prepareRollback(old, activeId) }
                        if (!current()) return
                        launchPrepared(restored, true)
                        if (!current()) return
                        confirmReplacement()
                        rollback = null
                        publish(restored, activeId, rejected(failure))
                        return
                    } catch (restoreError: Exception) {
                        Logs.w(restoreError)
                    }
                }
                if (current()) stopRunner(false, getString(R.string.service_failed))
            } finally {
                try {
                    if (candidate != null || rollback != null) {
                        dispose(candidate ?: rollback, nextPool, swapped)
                    }
                } catch (cleanup: Exception) {
                    Logs.w(cleanup)
                    if (current()) stopRunner(false, getString(R.string.service_failed))
                } finally {
                    if (cleanupUncertain) coreCleanupFailed = true
                    if (session.handoverJob === job) session.handoverJob = null
                }
            }
        }

        suspend fun startProcesses() {
            data.proxy!!.launch()
        }

        fun startRunner(ticket: String) {
            this as Context
            val intent = Intent(this, javaClass).putExtra(EXTRA_RESTART_TICKET, ticket)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }

        fun killProcesses() {
            try {
                data.proxy?.close()
            } finally {
                val lock = wakeLock
                wakeLock = null
                lock?.release()
            }
        }

        fun stopRunner(restart: Boolean = false, msg: String? = null) {
            if (DataStore.baseService === this) DataStore.baseService = null
            invalidateStartup()

            if (data.state == State.Stopping || (data.state == State.Stopped &&
                    (data.stoppingJob != null || data.restartTicket != null))) {
                if (!restart && data.pendingRestart) {
                    data.pendingRestart = false
                    data.restartTicket = null
                    if (data.state == State.Stopped) {
                        data.binder.stateChanged(State.Stopped, null) // same state, new button action
                        if (data.stoppingJob == null) data.finishStopped()
                    }
                }
                return
            }
            data.pendingRestart = restart && !data.destroyed
            data.notification?.destroy()
            data.notification = null
            this as Service

            data.controlRoute.begin(0L)
            data.changeState(State.Stopping)
            data.generation++

            val resetJob = data.detachNetwork()
            val handover = data.handoverJob
            val stopping = data.serviceScope.launch(start = CoroutineStart.LAZY) {
                val connecting = data.connectingJob
                connecting?.cancel()
                resetJob?.join()
                connecting?.join() // cannot close native resources while startup can still publish them
                handover?.join()
                // Begin plugin termination before native close; don't serialize the two waits.
                val pluginsStopped = data.pluginPool?.requestStop()
                val cleanup = withContext(Dispatchers.IO) {
                    runCatching {
                        try { killProcesses() } finally { pluginsStopped?.join() }
                    }
                }
                data.pluginPool = null
                cleanup.exceptionOrNull()?.let { Logs.w(it) }
                val data = data
                data.proxy = null
                data.replacingCore = false
                data.runningProfileId = 0L
                if (cleanup.isSuccess && !coreCleanupFailed) {
                    if (coreOwner === this@Interface) coreOwner = null
                } else {
                    coreCleanupFailed = true
                    data.pendingRestart = false
                }

                // Publish the real stop, then request the next start immediately. The CLOSE
                // receiver stays registered until Android consumes (or we cancel) the ticket.
                data.changeState(State.Stopped, msg ?: cleanup.exceptionOrNull()?.let {
                    "${getString(R.string.service_failed)}: ${Protocols.sanitizeErrorMessage(it.readableMessage)}"
                })
                val shouldRestart = data.pendingRestart && !data.destroyed && cleanup.isSuccess &&
                    DataStore.serviceMode == serviceMode
                if (shouldRestart) {
                    // Keep CLOSE live even between startForegroundService and Android delivering
                    // onStartCommand. A bound Service can survive stopSelf; identity is not a ticket.
                    val ticket = java.util.UUID.randomUUID().toString()
                    data.restartTicket = ticket
                    try { startRunner(ticket) } catch (e: RuntimeException) {
                        Logs.w(e)
                        data.finishStopped()
                        data.changeState(State.Stopped, getString(R.string.service_failed))
                    }
                } else data.finishStopped()
            }
            data.stoppingJob = stopping
            stopping.invokeOnCompletion {
                if (data.stoppingJob === stopping) data.stoppingJob = null
            }
            stopping.start()
        }

        fun persistStats() {
            // TODO NEW save app stats?
        }

        private fun newNetworkRecovery(active: ProxyInstance) = NetworkRecovery<android.net.Network>(data.serviceScope, SystemClock::elapsedRealtime,
                { DataStore.networkChangeResetConnections }, { DataStore.wakeResetConnections }) {
                withContext(Dispatchers.IO) { active.box.resetConnections() }
            }
        suspend fun preInit() {
            data.recovery = newNetworkRecovery(checkNotNull(data.proxy))
            data.underlayListening = true
            DefaultNetworkListener.start(this, beforeChange = { data.recovery?.networkChanging() }) { network, interfaceName ->
                data.underlayNetwork = network
                data.underlayName = interfaceName
                if (network != SagerNet.underlyingNetwork) {
                    SagerNet.underlyingNetwork = network
                    DataStore.vpnService?.updateUnderlyingNetwork()
                }
                data.recovery?.network(network, interfaceName)
            }
        }

        var wakeLock: PowerManager.WakeLock?
        fun acquireWakeLock()

        suspend fun lateInit() {
            wakeLock?.apply {
                release()
                wakeLock = null
            }

            if (DataStore.acquireWakeLock) {
                acquireWakeLock()
                data.notification?.postNotificationWakeLockStatus(true)
            } else {
                data.notification?.postNotificationWakeLockStatus(false)
            }
        }

        fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            this as Service
            val data = data
            val ticket = intent?.getStringExtra(EXTRA_RESTART_TICKET)
            if (ticket != null && (ticket != data.restartTicket || !data.pendingRestart || data.destroyed)) {
                // Android still requires foreground acknowledgement for a canceled delivery.
                if (data.notification == null) data.notification = createNotification("").apply { showImmediate() }
                if (data.state == State.Stopped && data.stoppingJob == null && !data.pendingRestart) {
                    data.finishStopped()
                }
                return Service.START_NOT_STICKY
            }
            if (DataStore.serviceMode != serviceMode) {
                // An old explicit intent can arrive after the user switches modes.
                // Satisfy the FGS start contract without publishing state for an inactive service.
                if (data.notification == null) data.notification = createNotification("").apply { showImmediate() }
                if (data.state == State.Stopped) {
                    data.finishStopped()
                    data.binder.stateChanged(State.Stopped, null)
                } else {
                    stopRunner()
                }
                return Service.START_NOT_STICKY
            }
            if (data.state != State.Stopped || data.stoppingJob != null) {
                // WHY: If `startForegroundService()` was called while teardown was active, we
                // must keep the old instance until its stop window has completed. Also satisfy
                // the Android 8+ foreground-start contract synchronously.
                if (data.notification == null) {
                    data.notification = createNotification("").apply { showImmediate() }
                } else {
                    data.notification?.showImmediate()
                }
                return Service.START_NOT_STICKY
            }
            data.pendingRestart = false
            data.restartTicket = null
            data.notification?.destroy()
            data.notification = null
            val oldOwner = coreOwner?.takeUnless { it === this }
            if (oldOwner != null && oldOwner.data.state != State.Stopping) oldOwner.stopRunner()
            val oldTeardown = oldOwner?.data?.stoppingJob
            val profile = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
            this as Context
            if (profile == null) { // gracefully shutdown: https://stackoverflow.com/q/47337857/2245107
                data.notification = createNotification("").apply { showImmediate() }
                stopRunner(false, getString(R.string.profile_empty))
                return Service.START_NOT_STICKY
            }

            val proxy = ProxyInstance(profile, this)
            data.proxy = proxy
            BootReceiver.enabled = DataStore.persistAcrossReboot
            if (!data.closeReceiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(Action.RELOAD)
                    addAction(Intent.ACTION_SHUTDOWN)
                    addAction(Action.CLOSE)
                    // addAction(Action.SWITCH_WAKE_LOCK)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                    }
                    addAction(Action.RESET_UPSTREAM_CONNECTIONS)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(
                        data.receiver,
                        filter,
                        "$packageName.SERVICE",
                        null,
                        Context.RECEIVER_EXPORTED
                    )
                } else {
                    registerReceiver(
                        data.receiver,
                        filter,
                        "$packageName.SERVICE",
                        null
                    )
                }
                data.closeReceiverRegistered = true
            }

            // Publish the captured startup target before Connecting becomes visible to the UI.
            val startupRoute = data.controlRoute.begin(profile.id)
            data.runningProfileId = profile.id
            DataStore.currentProfile = profile.id
            data.changeState(State.Connecting)
            val startGeneration = ++data.generation
            data.notification = createNotification(ServiceNotification.genTitle(profile)).apply {
                showImmediate()
            }
            val connectingJob = data.serviceScope.launch(start = CoroutineStart.LAZY) {
                try {
                    oldTeardown?.join()
                    if (DataStore.serviceMode != serviceMode) {
                        stopRunner()
                        return@launch
                    }
                    check(!coreCleanupFailed) { "Previous core cleanup failed; restart the app process" }
                    check(coreOwner == null || coreOwner === this@Interface)
                    coreOwner = this@Interface
                    DataStore.baseService = this@Interface
                    Executable.killAll()    // clean up old processes
                    preInit()
                    proxy.init()

                    proxy.processes = GuardedProcessPool {
                        if (startGeneration == data.generation && data.proxy === proxy) {
                            Logs.w(it)
                            stopRunner(false, Protocols.sanitizeErrorMessage(it.readableMessage))
                        }
                    }.also { data.pluginPool = it }

                    startProcesses()
                    lateInit()
                    if (startGeneration != data.generation || data.state != State.Connecting) {
                        throw CancellationException("stale service start")
                    }
                    if (DataStore.serviceMode != serviceMode) {
                        stopRunner()
                        return@launch
                    }
                    verifyStartup()
                    data.controlRoute.confirm(startupRoute) // A native selector callback may own a newer ticket.
                    data.changeState(State.Connected)
                    if (Build.VERSION.SDK_INT >= 23) data.updateIdleState()
                    data.recovery?.started()
                } catch (_: CancellationException) { // if the job was cancelled, it is canceller's responsibility to call stopRunner
                } catch (_: UnknownHostException) {
                    stopRunner(false, getString(R.string.invalid_server))
                } catch (e: PluginManager.PluginNotFoundException) {
                    Toast.makeText(this@Interface, e.readableMessage, Toast.LENGTH_SHORT).show()
                    Logs.w(e)
                    data.binder.missingPlugin(e.plugin)
                    stopRunner(false, null)
                } catch (exc: Throwable) {
                    val sanitized = Protocols.sanitizeErrorMessage(exc.readableMessage)
                    if (exc.javaClass.name.endsWith("proxyerror")) {
                        // error from golang
                        Logs.w(sanitized)
                    } else {
                        Logs.w(exc)
                    }
                    stopRunner(
                        false, "${getString(R.string.service_failed)}: $sanitized"
                    )
                } finally {
                    if (data.connectingJob === coroutineContext[Job]) data.connectingJob = null
                }
            }
            data.connectingJob = connectingJob
            connectingJob.start()
            return Service.START_NOT_STICKY
        }
    }

}
