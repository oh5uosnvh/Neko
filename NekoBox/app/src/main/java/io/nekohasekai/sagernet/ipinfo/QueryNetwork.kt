package io.nekohasekai.sagernet.ipinfo

import android.os.Build
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.proto.awaitLatencyCallback
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

internal interface QuerySource {
    val selfTitle: String
    // Unkeyed (e.g. injected) sources are sheet-local by default.
    val route: QueryRoute? get() = null
    val hasEntry: Boolean get() = route?.let { it.profileId != null } ?: true
    suspend fun server(): String?
    suspend fun addresses(host: String): List<String>
    suspend fun report(ip: String?): AddressReport?
    suspend fun entryReport(ip: String): AddressReport? = report(ip)
    suspend fun getJson(url: String, limit: Long, followRedirects: Boolean = true): String?
}

/** Per-query route snapshot. Never silently retry a connected query over direct. */
internal class QueryNetwork(private val service: () -> io.nekohasekai.sagernet.aidl.ISagerNetService?) : QuerySource {
    private val connected = DataStore.serviceState.connected
    private val profileId = if (connected) DataStore.currentProfile else 0L
    private val network = SagerNet.underlyingNetwork ?: if (!connected && Build.VERSION.SDK_INT >= 23)
        SagerNet.connectivity.activeNetwork else null
    override val route = QueryRoute(profileId.takeIf { connected }, network?.let {
        if (Build.VERSION.SDK_INT >= 23) it.networkHandle else it.hashCode().toLong()
    }, QueryRouteChanges.revisions.value)
    override val hasEntry = connected
    override val selfTitle = if (connected) "落地 IP" else "当前网络出口 IP（未连接）"
    private val port = if (connected) DataStore.mixedPort else 0
    private val client = if (connected && port !in 1..65535) null else {
        base.newBuilder().proxy(if (connected) Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)) else Proxy.NO_PROXY).build()
    }

    override suspend fun server(): String? = withContext(Dispatchers.IO) {
        if (profileId <= 0) return@withContext null
        val profile = SagerDatabase.proxyDao.getById(profileId) ?: return@withContext null
        if (profile.type == ProxyEntity.TYPE_CHAIN || (profile.type == ProxyEntity.TYPE_CONFIG && profile.configBean?.type != 1)) return@withContext null
        val bean = profile.requireBean()
        val server = if (bean is moe.matsuri.nb4a.proxy.config.ConfigBean) {
            // Raw single-outbound configs store the endpoint inside JSON, not in the bean placeholder.
            io.nekohasekai.sagernet.group.GroupHostMapping.entryAddresses(bean).singleOrNull()
        } else io.nekohasekai.sagernet.group.GroupHostMapping.effectiveServerAddress(bean)
        server?.let(ReportAddress::host)
    }

    override suspend fun addresses(host: String): List<String> {
        ReportAddress.literal(host)?.let { return listOf(it) }
        val name = ReportAddress.host(host) ?: return emptyList()
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) IpInfoStore.lookupEntryAsync(name) else {
            // Legacy system DNS has no cancellation handle. Drop late answers without holding the UI deadline.
            awaitLatencyCallback<List<InetAddress>>({}) { done ->
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
                    done(runCatching { (SagerNet.underlyingNetwork?.getAllByName(name) ?: InetAddress.getAllByName(name)).toList() }.getOrNull())
                })
            }
        }
        return addresses.orEmpty().mapNotNull { it.hostAddress?.let(ReportAddress::literal) }.filter(IpInfoStore::isUsableEntryIp).distinct()
    }

    override suspend fun entryReport(ip: String) = lookupAddressReport(ip, compact = true) { url, limit ->
        getJson(url, limit, followRedirects = false)
    }

    override suspend fun report(ip: String?): AddressReport? {
        if (connected && ip == null) {
            val binder = service() ?: return null
            return withContext(Dispatchers.IO) {
                val body = binder.queryExitReport(profileId) ?: return@withContext null
                AddressReport.parsePublic(body.decodeToString(), null)
            }
        }
        return lookupAddressReport(ip) { url, limit -> getJson(url, limit, followRedirects = false) }
    }

    override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? {
        val http = client ?: return null
        val request = Request.Builder().url(url).header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9").build()
        val call = (if (followRedirects) http else http.newBuilder().followRedirects(false).build()).newCall(request)
        return awaitLatencyCallback(call::cancel) { done -> call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = done(null)
            override fun onResponse(call: Call, response: Response) = response.use {
                done(if (it.code == 200) runCatching {
                    it.peekBody(limit + 1).takeIf { body -> body.contentLength() <= limit }?.string()
                }.getOrNull() else null)
            }
        }) }
    }

    companion object {
        private val base = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).followSslRedirects(false).build()
    }
}
