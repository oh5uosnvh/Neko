package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.ReloadDecision
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.ServiceNotification
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.fmt.tunnelInboundCount
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    internal fun tunInbound() = com.google.gson.JsonParser.parseString(config.config).asJsonObject
        .getAsJsonArray("inbounds").single { it.asJsonObject["type"]?.asString == "tun" }.asJsonObject

    internal fun hasGvisorTun() = tunInbound()["stack"]?.asString == "gvisor"

    internal fun prepareReplacement() {
        prepareConfig()
        libcore.Libcore.decodeAndroidConfig(config.config, moe.matsuri.nb4a.net.LocalResolverImpl)
    }

    internal fun prepareRollback(previous: ProxyInstance, activeId: Long) {
        config = previous.config
        lastSelectorGroupId = config.selectorGroupId
        activationProfileId = activeId
        preparePlugins()
    }

    internal suspend fun loadPreparedCore() = loadConfig()

    private var activationProfileId = profile.id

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
        launchCore()
        startTrafficPolling()
    }

    internal fun launchCoreForHandover() = launchCore(true)

    private fun launchCore(handover: Boolean = false) {
        box.setAsMain()
        if (handover) {
            launchExternal()
            box.startForHandover()
        } else super.launch()
        if (config.selectorGroupId >= 0L) {
            check(ReloadDecision.selectMember(config.profileTagMap[activationProfileId]) { box.selectOutbound(it) }) {
                "Unable to select configured profile $activationProfileId"
            }
        }
    }

    internal fun startTrafficPolling() {
        looper = service?.let {
            TrafficLooper(it.data, CoroutineScope(it.data.serviceScope.coroutineContext + Dispatchers.Default), activationProfileId).apply { start() }
        }
    }

    override fun close() = closeProxy(false)

    internal fun closeForHandover() = closeProxy(true)

    private fun closeProxy(handover: Boolean) {
        val traffic = looper
        looper = null
        traffic?.cancelPolling()
        try {
            // Release the native TUN/listeners before persisting and broadcasting traffic totals.
            closeResources(handover)
        } finally {
            runCatching { runBlocking { traffic?.stop() } }.onFailure { Logs.w(it) }
        }
    }
}
