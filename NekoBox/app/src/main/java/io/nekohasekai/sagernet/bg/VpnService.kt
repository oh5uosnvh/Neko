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
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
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

    override fun invalidateStartup() = tunnel.reset()

    override var wakeLock: PowerManager.WakeLock? = null

    @SuppressLint("WakelockTimeout")
    override fun acquireWakeLock() {
        wakeLock = SagerNet.power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sagernet:vpn")
            .apply { acquire() }
    }

    override fun killProcesses() {
        try {
            // Native owns the detached descriptor; closing a detached ParcelFileDescriptor
            // is not what tears down the Android VPN. Keep protect live until core close.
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

    fun startVpn(optionsJson: String, platformJson: String): Int = tunnel.handOff {
        val options = AndroidTunOptions.parse(optionsJson, platformJson, DataStore.ipv6Mode)
        val builder = Builder().setConfigureIntent(SagerNet.configureIntent(this))
            .setSession(getString(R.string.app_name))
            .setMtu(options.mtu)
        options.addresses.forEach { builder.addAddress(it.address, it.length) }
        options.dnsServers.forEach { builder.addDnsServer(it) }
        options.routes(DataStore.bypassLan, DataStore.enableFakeDns) {
            resources.getStringArray(R.array.bypass_private_route).asList()
        }.forEach { route ->
            val (address, length) = route.split('/')
            builder.addRoute(address, length.toInt())
        }

        updateUnderlyingNetwork(builder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(DataStore.meteredNetwork)

        // app route
        val packageName = packageName
        val proxyApps = DataStore.proxyApps
        var bypass = DataStore.bypass
        val workaroundSYSTEM = false /* DataStore.tunImplementation == TunImplementation.SYSTEM */
        val needBypassRootUid = workaroundSYSTEM || data.proxy!!.config.trafficMap.values.any {
            it[0].hysteriaBean?.protocol == HysteriaBean.PROTOCOL_FAKETCP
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

            val added = mutableListOf<String>()

            individual.apply {
                // Allow Matsuri itself using VPN.
                remove(packageName)
                if (!bypass) add(packageName)
            }.forEach {
                try {
                    if (bypass) {
                        builder.addDisallowedApplication(it)
                    } else {
                        builder.addAllowedApplication(it)
                    }
                    added.add(it)
                } catch (ex: PackageManager.NameNotFoundException) {
                    Logs.w(ex)
                }
            }

            if (bypass) {
                Logs.d("Add bypass: ${added.joinToString(", ")}")
            } else {
                Logs.d("Add allow: ${added.joinToString(", ")}")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DataStore.appendHttpProxy) {
            // WHY: Without loopback exclusions, Android WebView routes `http://127.0.0.1:9090` and
            // `ws://127.0.0.1:9090/{traffic,connections,logs}` through the HTTP forward proxy (`mixed-in`),
            // breaking WebSocket upgrades and causing Yacd dashboard authentication/connection failures.
            builder.setHttpProxy(
                ProxyInfo.buildDirectProxy(
                    LOCALHOST,
                    DataStore.mixedPort,
                    listOf("localhost", "127.0.0.1", "::1"),
                )
            )
        }

        val conn = builder.establish() ?: throw NullConnectionException()
        try {
            // Go receives the owned raw FD and closes it after dup; sing-tun owns the dup.
            conn.detachFd()
        } catch (error: Throwable) {
            runCatching { conn.close() }
            throw error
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