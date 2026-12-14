package io.nekohasekai.sagernet.bg

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ProxyInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.google.common.collect.ImmutableList
import com.google.common.collect.ImmutableSet
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import io.nekohasekai.sagernet.fmt.LOCALHOST
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.VpnRequestActivity
import android.net.VpnService as BaseVpnService

class VpnService : BaseVpnService(),
    BaseService.Interface {

    companion object {

        const val PRIVATE_VLAN4_CLIENT = "172.19.0.1"
        const val PRIVATE_VLAN4_ROUTER = "172.19.0.2"
        const val PRIVATE_VLAN6_CLIENT = "fdfe:dcba:9876::1"
        const val PRIVATE_VLAN6_ROUTER = "fdfe:dcba:9876::2"

    }

    private val tunnel = VpnTunnelState()
    // All accesses to these fields share the descriptor state machine's lock.
    private data class EstablishedPlan(
        val options: String, val platform: String, val ipv6Mode: Int, val plan: VpnBuilderPlan,
    )
    private data class Replacement(val config: ConfigBuildResult, val rollback: Boolean)
    private var establishedPlan: EstablishedPlan? = null
    private var replacement: Replacement? = null

    internal class IncompatiblePlan : IllegalStateException("NEKO_VPN_PLAN_CHANGED")

    internal fun checkReplacementSettings(config: ConfigBuildResult) = synchronized(tunnel) {
        val active = checkNotNull(establishedPlan)
        if (active.ipv6Mode != DataStore.ipv6Mode ||
            active.plan != buildVpnPlan(active.options, active.platform, config, active.ipv6Mode)
        ) throw IncompatiblePlan()
    }

    internal fun beginReplacement(config: ConfigBuildResult, rollback: Boolean = false) = synchronized(tunnel) {
        if (rollback) tunnel.retryReplacement() else tunnel.beginReplacement()
        replacement = Replacement(config, rollback)
    }

    internal fun confirmReplacement() = synchronized(tunnel) {
        verifyStartup()
        replacement = null
    }
    override val serviceMode: String get() = Key.MODE_VPN
    override val vpnEstablished: Boolean get() = tunnel.isEstablished

    override suspend fun startProcesses() {
        tunnel.begin()
        DataStore.vpnService = this
        libcore.Libcore.startProtectServer()
        super.startProcesses() // launch proxy instance
    }

    override fun verifyStartup() {
        check(tunnel.confirm()) { getString(R.string.vpn_tun_not_established) }
    }

    override fun invalidateStartup() {
        synchronized(tunnel) {
            establishedPlan = null
            replacement = null
            runCatching { tunnel.reset() }.onFailure { Logs.w(it) }
        }
    }

    override var wakeLock: PowerManager.WakeLock? = null

    @SuppressLint("WakelockTimeout")
    override fun acquireWakeLock() {
        wakeLock = SagerNet.power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sagernet:vpn")
            .apply { acquire() }
    }

    override fun killProcesses() {
        try {
            // Native owns its duplicate. Keep protect live until core close.
            super.killProcesses()
        } finally {
            releaseProtectServer()
        }
    }

    private fun releaseProtectServer() {
        if (DataStore.vpnService === this) {
            DataStore.vpnService = null
            libcore.Libcore.stopProtectServer()
        }
    }

    override fun onBind(intent: Intent) = when (intent.action) {
        SERVICE_INTERFACE -> super<BaseVpnService>.onBind(intent)
        else -> super<BaseService.Interface>.onBind(intent)
    }

    override val data = BaseService.Data(this)
    override val tag = "SagerNetVpnService"
    override fun createNotification(profileName: String) =
        ServiceNotification(this, profileName, "service-vpn")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (DataStore.serviceMode != serviceMode || prepare(this) == null) {
            return super<BaseService.Interface>.onStartCommand(intent, flags, startId)
        }
        startActivity(
            Intent(this, VpnRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        // We were started via startForegroundService(): we must call startForeground()
        // before stopping, otherwise Android 8+ crashes the process.
        if (data.notification == null) data.notification = createNotification("").apply { showImmediate() }
        stopRunner()
        return Service.START_NOT_STICKY
    }

    inner class NullConnectionException : NullPointerException(),
        BaseService.ExpectedException {
        override fun getLocalizedMessage() = getString(R.string.reboot_required)
    }

    fun startVpn(optionsJson: String, platformJson: String): Int = synchronized(tunnel) {
        val candidate = replacement
        if (candidate != null) {
            val active = checkNotNull(establishedPlan)
            if (!candidate.rollback) {
                if (active.ipv6Mode != DataStore.ipv6Mode ||
                    buildVpnPlan(optionsJson, platformJson, candidate.config, active.ipv6Mode) != active.plan
                ) throw IncompatiblePlan()
            } else {
                // Rollback uses the exact applied core snapshot, never edited preferences.
                val original = AndroidTunOptions.parse(active.options, active.platform, active.ipv6Mode)
                val restored = AndroidTunOptions.parse(optionsJson, platformJson, active.ipv6Mode)
                check(restored.mtu == original.mtu && restored.addresses == original.addresses &&
                    restored.dnsServers == original.dnsServers) { "Rollback does not match the retained TUN" }
            }
            return@synchronized tunnel.handOffReplacement()
        }
        val ipv6Mode = DataStore.ipv6Mode
        val plan = buildVpnPlan(optionsJson, platformJson, checkNotNull(data.proxy).config, ipv6Mode)
        val fd = tunnel.establish { establishPlan(plan) }
        establishedPlan = EstablishedPlan(optionsJson, platformJson, ipv6Mode, plan)
        fd
    }

    private fun establishPlan(plan: VpnBuilderPlan): VpnTunnelState.Descriptor {
        val builder = Builder().setConfigureIntent(SagerNet.configureIntent(this))
            .setSession(getString(R.string.app_name))
            .setMtu(plan.mtu)
        plan.addresses.forEach { builder.addAddress(it.address, it.length) }
        plan.dnsServers.forEach { builder.addDnsServer(it) }
        plan.routes.forEach { builder.addRoute(it.address, it.length) }

        updateUnderlyingNetwork(builder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            plan.metered?.let { builder.setMetered(it) }
        }
        plan.appRouting?.let { builder.applyAppRouting(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            plan.httpProxy?.let {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(it.host, it.port, it.exclusions))
            }
        }

        val conn = builder.establish() ?: throw NullConnectionException()
        return object : VpnTunnelState.Descriptor {
            override fun duplicate(): Int = ParcelFileDescriptor.dup(conn.fileDescriptor).use { it.detachFd() }
            override fun close() = conn.close()
        }
    }

    private fun buildVpnPlan(
        optionsJson: String, platformJson: String, config: ConfigBuildResult, ipv6Mode: Int,
    ): VpnBuilderPlan {
        val options = AndroidTunOptions.parse(optionsJson, platformJson, ipv6Mode)
        val routes = options.routes(DataStore.bypassLan, DataStore.enableFakeDns) {
            resources.getStringArray(R.array.bypass_private_route).asList()
        }.map { route ->
            val (address, length) = route.split('/')
            VpnBuilderPlan.Route(address, length.toInt())
        }
        val supportsQ = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val metered = if (supportsQ) DataStore.meteredNetwork else null
        val appRouting = resolveAppRouting(config)
        val httpProxy = if (supportsQ && DataStore.appendHttpProxy) {
            // WHY: Without loopback exclusions, Android WebView routes `http://127.0.0.1:9090` and
            // `ws://127.0.0.1:9090/{traffic,connections,logs}` through the HTTP forward proxy (`mixed-in`),
            // breaking WebSocket upgrades and causing Yacd dashboard authentication/connection failures.
            VpnBuilderPlan.HttpProxy(
                LOCALHOST,
                DataStore.mixedPort,
                ImmutableList.of("localhost", "127.0.0.1", "::1"),
            )
        } else null
        return VpnBuilderPlan(
            mtu = options.mtu,
            addresses = ImmutableList.copyOf(options.addresses),
            dnsServers = ImmutableList.copyOf(options.dnsServers),
            routes = ImmutableList.copyOf(routes),
            appRouting = appRouting,
            httpProxy = httpProxy,
            metered = metered,
        )
    }

    private fun resolveAppRouting(config: ConfigBuildResult): VpnBuilderPlan.AppRouting? {
        val packageName = packageName
        val proxyApps = DataStore.proxyApps
        var bypass = DataStore.bypass
        val workaroundSYSTEM = false /* DataStore.tunImplementation == TunImplementation.SYSTEM */
        val needBypassRootUid = workaroundSYSTEM || config.trafficMap.values.any {
            it.firstOrNull()?.hysteriaBean?.protocol == HysteriaBean.PROTOCOL_FAKETCP
        }

        if (proxyApps || needBypassRootUid) {
            val individual = mutableSetOf<String>()
            val allApps by lazy {
                packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS).filter {
                    when (it.packageName) {
                        packageName -> false
                        "android" -> true
                        else -> it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true
                    }
                }.map {
                    it.packageName
                }
            }
            if (proxyApps) {
                individual.addAll(DataStore.individual.split('\n').filter { it.isNotBlank() })
                if (bypass && needBypassRootUid) {
                    val individualNew = allApps.toMutableList()
                    individualNew.removeAll(individual)
                    individual.clear()
                    individual.addAll(individualNew)
                    bypass = false
                }
            } else {
                individual.addAll(allApps)
                bypass = false
            }

            // Allow Matsuri itself using VPN.
            individual.remove(packageName)
            if (!bypass) individual.add(packageName)
            return VpnBuilderPlan.AppRouting(bypass, ImmutableSet.copyOf(individual))
        }
        return null
    }

    private fun Builder.applyAppRouting(routing: VpnBuilderPlan.AppRouting) {
        val added = mutableListOf<String>()
        routing.packages.forEach {
            try {
                if (routing.bypass) {
                    addDisallowedApplication(it)
                } else {
                    addAllowedApplication(it)
                }
                added.add(it)
            } catch (ex: PackageManager.NameNotFoundException) {
                Logs.w(ex)
            }
        }

        if (routing.bypass) {
            Logs.d("Add bypass: ${added.joinToString(", ")}")
        } else {
            Logs.d("Add allow: ${added.joinToString(", ")}")
        }
    }

    fun updateUnderlyingNetwork(builder: Builder? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            val nets = SagerNet.underlyingNetwork?.let { arrayOf(it) }
            if (builder != null) {
                builder.setUnderlyingNetworks(nets)
            } else {
                setUnderlyingNetworks(nets)
            }
        }
    }

    override fun onRevoke() {
        // Android may call onRevoke off the main thread. Invalidate binder readiness at once;
        // service-generation and notification changes are confined to the service main thread.
        invalidateStartup()
        runOnMainDispatcher { stopRunner() }
    }

    override fun onDestroy() {
        invalidateStartup()
        data.close()
        data.binder.close()
        super.onDestroy()
    }
}