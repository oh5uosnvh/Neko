package io.nekohasekai.sagernet.database


import android.os.Binder
import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.group.SubscriptionUserAgentPolicy
import io.nekohasekai.sagernet.bg.proto.LatencySettings
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.TunImplementation
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.VpnService
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.database.preference.RoomPreferenceDataStore
import io.nekohasekai.sagernet.ktx.boolean
import io.nekohasekai.sagernet.ktx.int
import io.nekohasekai.sagernet.ktx.long
import io.nekohasekai.sagernet.ktx.parsePort
import io.nekohasekai.sagernet.ktx.string
import io.nekohasekai.sagernet.ktx.stringToInt
import io.nekohasekai.sagernet.ktx.stringToIntIfExists
import io.nekohasekai.sagernet.ui.PageTransitionTiming
import moe.matsuri.nb4a.TempDatabase

object DataStore : OnPreferenceDataStoreChangeListener {

    // share service state in main & bg process
    @Volatile
    var serviceState = BaseService.State.Idle
        set(value) {
            val routeChanged = field.connected != value.connected
            field = value
            if (routeChanged) io.nekohasekai.sagernet.ipinfo.QueryRouteChanges.changed()
        }

    val configurationStore = RoomPreferenceDataStore(PublicDatabase.kvPairDao)
    val profileCacheStore = RoomPreferenceDataStore(TempDatabase.profileCacheDao)

    // Preserve pre26 keys so existing installs and version-1 settings backups work unchanged.
    var webdavServer: String?
        get() = configurationStore.getString(Key.WEBDAV_SERVER)
        set(value) = configurationStore.putString(Key.WEBDAV_SERVER, value)
    var webdavUsername: String?
        get() = configurationStore.getString(Key.WEBDAV_USERNAME)
        set(value) = configurationStore.putString(Key.WEBDAV_USERNAME, value)
    var webdavPassword: String?
        get() = configurationStore.getString(Key.WEBDAV_PASSWORD)
        set(value) = configurationStore.putString(Key.WEBDAV_PASSWORD, value)
    var webdavPath: String?
        get() = configurationStore.getString(Key.WEBDAV_PATH) ?: "NekoBox"
        set(value) = configurationStore.putString(Key.WEBDAV_PATH, value)

    // last used, but may not be running
    private var storedCurrentProfile by configurationStore.long(Key.PROFILE_CURRENT)
    // A selector callback may follow a write from the service process. Compare process-local
    // notifications, not the DB row (which may already contain the new ID).
    private val lastNotifiedProfile = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)
    var currentProfile: Long
        get() = storedCurrentProfile
        set(value) {
            storedCurrentProfile = value
            notifyCurrentProfile(value)
        }

    // A :bg callback is a notification about a committed row, not a new selection command.
    fun notifyCurrentProfile(id: Long) {
        if (lastNotifiedProfile.getAndSet(id) != id && serviceState.connected)
            io.nekohasekai.sagernet.ipinfo.QueryRouteChanges.changed()
    }

    var selectedProxy by configurationStore.long(Key.PROFILE_ID)
    var selectedGroup by configurationStore.long(Key.PROFILE_GROUP) { currentGroupId() } // "ungrouped" group id = 1

    // only in bg process; also read by native callbacks and worker threads
    @Volatile
    var vpnService: VpnService? = null
    @Volatile
    var baseService: BaseService.Interface? = null

    // main

    private val runningTestGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private val activeTestToken = java.util.concurrent.atomic.AtomicInteger(0)

    val runningTest: Boolean
        get() = activeTestToken.get() != 0

    /**
     * Attempts to claim the exclusive test execution token when no test is active.
     *
     * @return A non-zero generation token if acquired, or `0` if another test is running.
     */
    fun acquireTestToken(): Int {
        var next = runningTestGeneration.incrementAndGet()
        if (next == 0) next = runningTestGeneration.incrementAndGet()
        return if (activeTestToken.compareAndSet(0, next)) next else 0
    }

    /**
     * Force a new test token, invalidating whichever run holds the current one.
     *
     * A stalled test (plugin start, blocked DNS, a hung node) can hold the token
     * indefinitely and make every later test a silent no-op. The caller is responsible
     * for cancelling the previous run; calling [isTestTokenActive] inside each run then
     * prevents stale results from overwriting the new run.
     *
     * @return Newly active non-zero generation token.
     */
    fun forceTestToken(): Int {
        var next = runningTestGeneration.incrementAndGet()
        if (next == 0) next = runningTestGeneration.incrementAndGet()
        activeTestToken.set(next)
        return next
    }

    /**
     * Returns `true` if [token] is non-zero and still matches the currently active test run.
     */
    fun isTestTokenActive(token: Int): Boolean = token != 0 && activeTestToken.get() == token

    /**
     * Releases [token] only if it is still the active test token, ensuring a cancelled
     * older run can never clear the token held by a newer forced run.
     */
    fun releaseTestToken(token: Int) {
        if (token != 0) {
            activeTestToken.compareAndSet(token, 0)
        }
    }

    fun currentGroupId(): Long {
        val currentSelected = configurationStore.getLong(Key.PROFILE_GROUP, -1)
        if (currentSelected > 0L && SagerDatabase.groupDao.containsId(currentSelected)) return currentSelected
        val groups = SagerDatabase.groupDao.allGroups()
        if (groups.isNotEmpty()) {
            val groupId = groups[0].id
            selectedGroup = groupId
            return groupId
        }
        val groupId = SagerDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
        selectedGroup = groupId
        return groupId
    }

    fun currentGroup(): ProxyGroup {
        var group: ProxyGroup? = null
        val currentSelected = configurationStore.getLong(Key.PROFILE_GROUP, -1)
        if (currentSelected > 0L) {
            group = SagerDatabase.groupDao.getById(currentSelected)
        }
        if (group != null) return group
        val groups = SagerDatabase.groupDao.allGroups()
        if (groups.isEmpty()) {
            group = ProxyGroup(ungrouped = true).apply {
                id = SagerDatabase.groupDao.createGroup(this)
            }
        } else {
            group = groups[0]
        }
        selectedGroup = group.id
        return group
    }

    fun selectedGroupForImport(): Long {
        val current = currentGroup()
        if (current.type == GroupType.BASIC) return current.id
        val groups = SagerDatabase.groupDao.allGroups()
        return groups.find { it.type == GroupType.BASIC }?.id
            ?: ProxyGroup(ungrouped = true).apply {
                id = SagerDatabase.groupDao.createGroup(this)
            }.id
    }

    var appTLSVersion by configurationStore.string(Key.APP_TLS_VERSION)
    var enableClashAPI by configurationStore.boolean(Key.ENABLE_CLASH_API) { false }
    var alwaysFindProcess by configurationStore.boolean(Key.ALWAYS_FIND_PROCESS) { false }
    var enableCacheFile by configurationStore.boolean(Key.ENABLE_CACHE_FILE) { true }
    var routeMode by configurationStore.int("routeMode") { 0 } // 0 = 智能分流 (Rule), 1 = 全局代理 (Global)
    var profileLayoutMode by configurationStore.int("profileLayoutMode") { 0 } // 0 = 单列, 1 = 双列
    var hideFailedNodeCards by configurationStore.boolean("hideFailedNodeCards")
    var customNodeFilterEnabled by configurationStore.boolean("customNodeFilterEnabled")

    var pageTransitionDurationMs: Int
        get() {
            val saved = configurationStore.getInt(PageTransitionTiming.KEY)
            return PageTransitionTiming.durationMs(saved) {
                configurationStore.getString(PageTransitionTiming.LEGACY_KEY)
            }
        }
        set(value) = configurationStore.putInt(PageTransitionTiming.KEY,
            PageTransitionTiming.durationMs(value) { null })

    var swipeToSwitchGroup by configurationStore.boolean(Key.SWIPE_TO_SWITCH_GROUP) { true }

    // Preserve pre26 integer/float settings while writing decimal values consistently.
    var dragScrollSpeed: Float
        get() {
            val key = "dragScrollSpeed"
            val value = configurationStore.getString(key, null)?.toFloatOrNull()
                ?: configurationStore.getFloat(key, Float.NaN).takeIf { it.isFinite() }
                ?: configurationStore.getInt(key, 5).toFloat()
            return io.nekohasekai.sagernet.ui.DragScrollPolicy.normalize(value)
        }
        set(value) = configurationStore.putString(
            "dragScrollSpeed", io.nekohasekai.sagernet.ui.DragScrollPolicy.normalize(value).toString()
        )

    var allowInsecureOnRequest by configurationStore.boolean(Key.ALLOW_INSECURE_ON_REQUEST)
    var networkChangeResetConnections by configurationStore.boolean(Key.NETWORK_CHANGE_RESET_CONNECTIONS) { true }
    var wakeResetConnections by configurationStore.boolean(Key.WAKE_RESET_CONNECTIONS)

    //

    var isExpert by configurationStore.boolean(Key.APP_EXPERT)
    var appTheme by configurationStore.int(Key.APP_THEME)
    var nightTheme by configurationStore.stringToInt(Key.NIGHT_THEME)
    var serviceMode by configurationStore.string(Key.SERVICE_MODE) { Key.MODE_VPN }

    var trafficSniffing by configurationStore.stringToInt(Key.TRAFFIC_SNIFFING) { 2 }
    var resolveDestination by configurationStore.boolean(Key.RESOLVE_DESTINATION)

    var mtu by configurationStore.stringToInt(Key.MTU) { 9000 }

    var bypassLan by configurationStore.boolean(Key.BYPASS_LAN)
    var bypassLanInCore by configurationStore.boolean(Key.BYPASS_LAN_IN_CORE)

    var allowAccess by configurationStore.boolean(Key.ALLOW_ACCESS)
    var speedInterval by configurationStore.stringToInt(Key.SPEED_INTERVAL) { 1000 }
    var showGroupInNotification by configurationStore.boolean("showGroupInNotification")

    var globalCustomConfig by configurationStore.string(Key.GLOBAL_CUSTOM_CONFIG) { "" }

    var remoteDns by configurationStore.string(Key.REMOTE_DNS) { "https://dns.google/dns-query" }
    var directDns by configurationStore.string(Key.DIRECT_DNS) { "https://223.5.5.5/dns-query" }
    var enableDnsRouting by configurationStore.boolean(Key.ENABLE_DNS_ROUTING) { true }
    var enableFakeDns by configurationStore.boolean(Key.ENABLE_FAKEDNS) { false }

    var rulesProvider by configurationStore.stringToInt(Key.RULES_PROVIDER) { 1 }
    var logLevel by configurationStore.stringToInt(Key.LOG_LEVEL) { 1 }
    var logBufSize by configurationStore.int(Key.LOG_BUF_SIZE) { 0 }

    var acquireWakeLock by configurationStore.boolean(Key.ACQUIRE_WAKE_LOCK)
    var hideFromRecentApps by configurationStore.boolean(Key.HIDE_FROM_RECENT_APPS)

    // hopefully hashCode = mHandle doesn't change, currently this is true from KitKat to Nougat
    private val userIndex by lazy { Binder.getCallingUserHandle().hashCode() }
    var mixedPort: Int
        get() = getLocalPort(Key.MIXED_PORT, 7890)
        set(value) = saveLocalPort(Key.MIXED_PORT, value)

    fun initGlobal() {
        if (configurationStore.getString(Key.MIXED_PORT) == null) {
            mixedPort = mixedPort
        }
    }


    private fun getLocalPort(key: String, default: Int): Int {
        return parsePort(configurationStore.getString(key), default + userIndex)
    }

    private fun saveLocalPort(key: String, value: Int) {
        configurationStore.putString(key, "$value")
    }

    var ipv6Mode by configurationStore.stringToInt(Key.IPV6_MODE) { IPv6Mode.DISABLE }

    var meteredNetwork by configurationStore.boolean(Key.METERED_NETWORK)
    var proxyApps by configurationStore.boolean(Key.PROXY_APPS)
    var bypass by configurationStore.boolean(Key.BYPASS_MODE) { true }
    var individual by configurationStore.string(Key.INDIVIDUAL)
    var showDirectSpeed by configurationStore.boolean(Key.SHOW_DIRECT_SPEED) { true }

    val persistAcrossReboot by configurationStore.boolean(Key.PERSIST_ACROSS_REBOOT) { false }

    var appendHttpProxy by configurationStore.boolean(Key.APPEND_HTTP_PROXY)
    internal val connectionTestAddress: LatencySettings.Address
        get() = LatencySettings.readAddress(
            configurationStore.getString(Key.CONNECTION_TEST_URL),
            configurationStore.getString(Key.CONNECTION_TEST_CUSTOM_URL),
        )
    internal fun saveConnectionTestAddress(address: LatencySettings.Address) {
        configurationStore.putString(Key.CONNECTION_TEST_CUSTOM_URL, LatencySettings.explicitCustomMarker(address))
        configurationStore.putString(Key.CONNECTION_TEST_URL, address.url)
    }

    val connectionTestURL: String get() = connectionTestAddress.url

    fun connectionTestUrlForGroup(groupId: Long): String = LatencySettings.resolveUrl(
        SagerDatabase.groupDao.getById(groupId)?.connectionTestOverride,
    ) { connectionTestURL }

    var connectionTestTimeoutMs: Int
        get() = LatencySettings.timeout(configurationStore.getString(Key.CONNECTION_TEST_TIMEOUT))
        set(value) = configurationStore.putString(Key.CONNECTION_TEST_TIMEOUT, value.toString())
    private var storedTestConcurrency by configurationStore.int("connectionTestConcurrent") { LatencySettings.DEFAULT_CONCURRENCY }
    var connectionTestConcurrent: Int
        get() = LatencySettings.concurrency(storedTestConcurrency)
        set(value) { storedTestConcurrency = LatencySettings.concurrency(value) }
    var alwaysShowAddress by configurationStore.boolean(Key.ALWAYS_SHOW_ADDRESS)

    /** Legacy address masking is retained for other settings, not the topology menu. */
    var hideNodeAddress by configurationStore.boolean(Key.HIDE_NODE_ADDRESS) { false }

    /** Display-only: tests may fill the cache while inline topology stays hidden. */
    var hideTopologyInformation by configurationStore.boolean(Key.HIDE_TOPOLOGY_INFORMATION) { false }
    var topologyAddressSplitMigratedV1 by configurationStore.boolean("topologyAddressSplitMigratedV1") { false }

    @Synchronized
    fun migrateTopologyAddressSplit() {
        if (topologyAddressSplitMigratedV1) return
        hideTopologyInformation = io.nekohasekai.sagernet.ipinfo.TopologyDisplayPolicy.migratedHidden(
            configurationStore.getBoolean(Key.HIDE_TOPOLOGY_INFORMATION), hideNodeAddress,
        )
        hideNodeAddress = false
        topologyAddressSplitMigratedV1 = true
    }

    /** 在卡片上显示入口/出口 IP 归属（服务商）。 */
    var showNodeIpOwner by configurationStore.boolean(Key.SHOW_NODE_IP_OWNER) { true }

    /** 用户首次确认过出入口 IP / ASN 查询隐私提示后记住授权，后续点击一键直查。 */
    var ipProbeConsentGranted by configurationStore.boolean("ipProbeConsentGranted") { false }

    /** 标记是否已清理旧版本可能遗留的非严格代理出口 IP 缓存。 */
    var ipExitStrictMigrationDone by configurationStore.boolean("ipExitStrictMigrationDone") { false }

    /** 修复旧版 global_preferences.xml 缺失 defaultValue="true" 导致进过设置页后默认关闭拓扑展示的问题。 */
    var topologyDisplayRestoredV1 by configurationStore.boolean("topologyDisplayRestoredV1") { false }

    var tunImplementation by configurationStore.stringToInt(Key.TUN_IMPLEMENTATION) { TunImplementation.GVISOR }
    var profileTrafficStatistics by configurationStore.boolean(Key.PROFILE_TRAFFIC_STATISTICS) { true }

    var yacdURL by configurationStore.string("yacdURL") { "http://127.0.0.1:9090/panel/metacubexd/" }
    var dashboardPanel by configurationStore.string("dashboardPanel") { "metacubexd" }
    var dashboardBuiltInMcxdMigrated by configurationStore.boolean("dashboardBuiltInMcxdMigrated") { false }
    var dashboardLegacySwCacheClearedV1 by configurationStore.boolean("dashboardLegacySwCacheClearedV1") { false }

    // protocol

    var globalAllowInsecure by configurationStore.boolean(Key.GLOBAL_ALLOW_INSECURE) { false }
    var allowFakeTcpRoot by configurationStore.boolean(Key.ALLOW_FAKETCP_ROOT) { false }

    // old cache, DO NOT ADD

    var dirty by profileCacheStore.boolean(Key.PROFILE_DIRTY)
    var editingId by profileCacheStore.long(Key.PROFILE_ID)
    var editingGroup by profileCacheStore.long(Key.PROFILE_GROUP)
    var profileName by profileCacheStore.string(Key.PROFILE_NAME)
    var serverAddress by profileCacheStore.string(Key.SERVER_ADDRESS)
    var serverPort by profileCacheStore.stringToInt(Key.SERVER_PORT)
    var serverPorts by profileCacheStore.string("serverPorts")
    var serverUsername by profileCacheStore.string(Key.SERVER_USERNAME)
    var serverPassword by profileCacheStore.string(Key.SERVER_PASSWORD)
    var serverPassword1 by profileCacheStore.string(Key.SERVER_PASSWORD1)
    var serverMethod by profileCacheStore.string(Key.SERVER_METHOD)

    var sharedStorage by profileCacheStore.string("sharedStorage")

    var serverProtocol by profileCacheStore.string(Key.SERVER_PROTOCOL)
    var serverObfs by profileCacheStore.string(Key.SERVER_OBFS)

    var serverNetwork by profileCacheStore.string(Key.SERVER_NETWORK)
    var serverHost by profileCacheStore.string(Key.SERVER_HOST)
    var serverPath by profileCacheStore.string(Key.SERVER_PATH)
    var serverSNI by profileCacheStore.string(Key.SERVER_SNI)
    var serverEncryption by profileCacheStore.string(Key.SERVER_ENCRYPTION)
    var serverALPN by profileCacheStore.string(Key.SERVER_ALPN)
    var serverCertificates by profileCacheStore.string(Key.SERVER_CERTIFICATES)
    var serverMTU by profileCacheStore.stringToInt(Key.SERVER_MTU)
    var serverPortRange by profileCacheStore.string(Key.SERVER_PORT_RANGE)
    var serverMultiplexing by profileCacheStore.string(Key.SERVER_MULTIPLEXING)
    var serverHandshakeMode by profileCacheStore.string(Key.SERVER_HANDSHAKE_MODE)
    var serverHeaders by profileCacheStore.string(Key.SERVER_HEADERS)
    var serverAllowInsecure by profileCacheStore.boolean(Key.SERVER_ALLOW_INSECURE)

    var serverAuthType by profileCacheStore.stringToInt(Key.SERVER_AUTH_TYPE)
    var serverUploadSpeed by profileCacheStore.stringToInt(Key.SERVER_UPLOAD_SPEED)
    var serverDownloadSpeed by profileCacheStore.stringToInt(Key.SERVER_DOWNLOAD_SPEED)
    var serverStreamReceiveWindow by profileCacheStore.stringToIntIfExists(Key.SERVER_STREAM_RECEIVE_WINDOW)
    var serverConnectionReceiveWindow by profileCacheStore.stringToIntIfExists(Key.SERVER_CONNECTION_RECEIVE_WINDOW)
    var serverDisableMtuDiscovery by profileCacheStore.boolean(Key.SERVER_DISABLE_MTU_DISCOVERY)
    var serverHopInterval by profileCacheStore.stringToInt(Key.SERVER_HOP_INTERVAL) { 10 }

    var protocolVersion by profileCacheStore.stringToInt(Key.PROTOCOL_VERSION) { 2 } // default is SOCKS5

    var serverProtocolInt by profileCacheStore.stringToInt(Key.SERVER_PROTOCOL)
    var serverPrivateKey by profileCacheStore.string(Key.SERVER_PRIVATE_KEY)
    var serverInsecureConcurrency by profileCacheStore.stringToInt(Key.SERVER_INSECURE_CONCURRENCY)

    var serverUDPRelayMode by profileCacheStore.string(Key.SERVER_UDP_RELAY_MODE)
    var serverCongestionController by profileCacheStore.string(Key.SERVER_CONGESTION_CONTROLLER)
    var serverDisableSNI by profileCacheStore.boolean(Key.SERVER_DISABLE_SNI)
    var serverReduceRTT by profileCacheStore.boolean(Key.SERVER_REDUCE_RTT)

    var routeName by profileCacheStore.string(Key.ROUTE_NAME)
    var routeDomain by profileCacheStore.string(Key.ROUTE_DOMAIN)
    var routeIP by profileCacheStore.string(Key.ROUTE_IP)
    var routePort by profileCacheStore.string(Key.ROUTE_PORT)
    var routeSourcePort by profileCacheStore.string(Key.ROUTE_SOURCE_PORT)
    var routeNetwork by profileCacheStore.string(Key.ROUTE_NETWORK)
    var routeSource by profileCacheStore.string(Key.ROUTE_SOURCE)
    var routeProtocol by profileCacheStore.string(Key.ROUTE_PROTOCOL)
    var routeOutbound by profileCacheStore.stringToInt(Key.ROUTE_OUTBOUND)
    var routeOutboundRule by profileCacheStore.long(Key.ROUTE_OUTBOUND + "Long")
    var routePackages by profileCacheStore.string(Key.ROUTE_PACKAGES)

    var frontProxy by profileCacheStore.long(Key.GROUP_FRONT_PROXY + "Long")
    var landingProxy by profileCacheStore.long(Key.GROUP_LANDING_PROXY + "Long")
    var frontProxyTmp by profileCacheStore.stringToInt(Key.GROUP_FRONT_PROXY)
    var landingProxyTmp by profileCacheStore.stringToInt(Key.GROUP_LANDING_PROXY)

    var serverConfig: String
        get() = TempDatabase.readServerConfig()
        set(value) = profileCacheStore.putString(Key.SERVER_CONFIG, value)
    var serverCustom by profileCacheStore.string(Key.SERVER_CUSTOM)
    var serverCustomOutbound by profileCacheStore.string(Key.SERVER_CUSTOM_OUTBOUND)
    var serverUserId by profileCacheStore.string(Key.SERVER_USER_ID)
    var serverPinnedCertChainSha256 by profileCacheStore.string(Key.SERVER_PINNED_CERT_CHAIN_SHA256)

    var groupName by profileCacheStore.string(Key.GROUP_NAME)
    var groupType by profileCacheStore.stringToInt(Key.GROUP_TYPE)
    var groupOrder by profileCacheStore.stringToInt(Key.GROUP_ORDER)
    var groupIsSelector by profileCacheStore.boolean(Key.GROUP_IS_SELECTOR)
    var groupSubscriptionFilterMode by profileCacheStore.int(Key.GROUP_SUBSCRIPTION_FILTER_MODE)
    var groupSubscriptionFilterInclude by profileCacheStore.string(Key.GROUP_SUBSCRIPTION_FILTER_INCLUDE)
    var groupSubscriptionFilterExclude by profileCacheStore.string(Key.GROUP_SUBSCRIPTION_FILTER_EXCLUDE)
    var groupConfigurationFilterMode by profileCacheStore.int(Key.GROUP_CONFIGURATION_FILTER_MODE)
    var groupConfigurationFilterInclude by profileCacheStore.string(Key.GROUP_CONFIGURATION_FILTER_INCLUDE)
    var groupConfigurationFilterExclude by profileCacheStore.string(Key.GROUP_CONFIGURATION_FILTER_EXCLUDE)

    var subscriptionLink by profileCacheStore.string(Key.SUBSCRIPTION_LINK)
    var subscriptionForceResolve by profileCacheStore.boolean(Key.SUBSCRIPTION_FORCE_RESOLVE)
    var subscriptionDeduplication by profileCacheStore.boolean(Key.SUBSCRIPTION_DEDUPLICATION)
    var subscriptionUpdateWhenConnectedOnly by profileCacheStore.boolean(Key.SUBSCRIPTION_UPDATE_WHEN_CONNECTED_ONLY)
    var subscriptionUserAgent by profileCacheStore.string(Key.SUBSCRIPTION_USER_AGENT)
    var subscriptionUaMask by configurationStore.int("subscriptionUaMask") { SubscriptionUserAgentPolicy.ALL_PRESETS_MASK }
    var subscriptionUaCustom by configurationStore.string("subscriptionUaCustom") { "" }
    var subscriptionGroupUaMask by profileCacheStore.int("subscriptionGroupUaMask") { -1 }
    var subscriptionAutoUpdate by profileCacheStore.boolean(Key.SUBSCRIPTION_AUTO_UPDATE)
    var subscriptionAutoUpdateDelay by profileCacheStore.stringToInt(Key.SUBSCRIPTION_AUTO_UPDATE_DELAY) { 360 }
    var subscriptionNodeDns by profileCacheStore.string(Key.SUBSCRIPTION_NODE_DNS)
    var groupDirectDns by profileCacheStore.string(Key.GROUP_DIRECT_DNS)
    var groupConnectionTestOverride: String?
        get() = profileCacheStore.getString(Key.GROUP_CONNECTION_TEST_URL)
        set(value) = profileCacheStore.putString(Key.GROUP_CONNECTION_TEST_URL, value)
    var subscriptionAutoAdoptNodeDns by profileCacheStore.boolean(Key.SUBSCRIPTION_AUTO_ADOPT_NODE_DNS)

    var rulesFirstCreate by configurationStore.boolean("rulesFirstCreate")

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
    }
}
