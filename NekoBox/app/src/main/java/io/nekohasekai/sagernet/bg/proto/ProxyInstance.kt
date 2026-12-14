package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.ReloadDecision
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.ServiceNotification
import io.nekohasekai.sagernet.bg.closeInOrder
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.fmt.tunnelInboundCount
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import kotlinx.coroutines.runBlocking


class ProxyInstance(profile: ProxyEntity, var service: BaseService.Interface? = null) :
    BoxInstance(profile) {

    var notTmp = true

    var lastSelectorGroupId = -1L
    var displayProfileName = ServiceNotification.genTitle(profile)

    // for TrafficLooper
    var looper: TrafficLooper? = null

    override fun buildConfig() {
        val mode = service?.serviceMode
        if (mode == null || !notTmp) super.buildConfig()
        else {
            config = buildConfig(profile, serviceMode = mode)
            if (mode == Key.MODE_VPN) config.config.tunnelInboundCount()?.let { count ->
                check(count == 1) { SagerNet.application.getString(R.string.vpn_tun_required) }
            }
        }
        lastSelectorGroupId = super.config.selectorGroupId
    }

    // only use this in temporary instance
    fun buildConfigTmp() {
        notTmp = false
        buildConfig()
    }

    override suspend fun init() {
        super.init()
    }

    override suspend fun loadConfig() {
        super.loadConfig()
        val statsTags = hashSetOf(
            io.nekohasekai.sagernet.fmt.TAG_PROXY,
            io.nekohasekai.sagernet.fmt.TAG_BYPASS,
            io.nekohasekai.sagernet.fmt.TAG_DIRECT,
        ).apply {
            addAll(config.trafficMap.keys)
        }
        box.setV2rayStats(statsTags.joinToString("\n"))
    }

    override fun launch() {
        box.setAsMain()
        super.launch() // start box
        if (config.selectorGroupId >= 0L) {
            check(ReloadDecision.selectMember(config.profileTagMap[profile.id]) { box.selectOutbound(it) }) {
                "Unable to select configured profile ${profile.id}"
            }
        }
        runOnDefaultDispatcher {
            looper = service?.let { TrafficLooper(it.data, this) }
            looper?.start()
        }
    }

    @Volatile
    private var tunnelClosed = false

    /** Release VPN routing before waiting for statistics, DNS reset, or plugin teardown. */
    @Synchronized
    fun closeTunnel(): Boolean {
        if (tunnelClosed) return true
        if (!isBoxInitialized) return false
        box.closeTun()
        tunnelClosed = true
        return true
    }

    override fun close() {
        closeInOrder(
            // BaseService decides whether a VPN handover is restarting. The local
            // instance cannot infer that safely and must not detach a live TUN.
            { if (service == null) closeTunnel() },
            { try { runBlocking { looper?.stop() } } finally { looper = null } },
            { super.close() },
        ).getOrThrow()
    }
}
