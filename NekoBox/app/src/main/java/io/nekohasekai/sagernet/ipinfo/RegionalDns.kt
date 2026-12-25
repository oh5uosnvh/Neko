package io.nekohasekai.sagernet.ipinfo

import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrl

internal object RegionalDns {
    private val views = linkedMapOf(
        "广东移动" to "211.136.192.0/24", "广东联通" to "210.21.196.0/24", "广东电信" to "202.96.128.0/24",
        "上海移动" to "211.136.150.0/24", "上海联通" to "210.22.70.0/24", "上海电信" to "202.96.209.0/24",
        "北京移动" to "211.136.28.0/24", "北京联通" to "123.123.123.0/24", "北京电信" to "219.141.136.0/24",
    )
    internal data class Provider(val id: String, val endpoint: String)
    internal val providers = listOf(
        Provider("alibaba", "https://dns.alidns.com/resolve"),
        Provider("google", "https://dns.google/resolve"),
    )
    private val reserved = listOf("localhost", "local", "lan", "internal", "home", "arpa", "onion", "invalid", "test", "example")
    private fun publicName(host: String) = '.' in host && reserved.none { host == it || host.endsWith(".$it") }
    internal fun cacheKey(provider: Provider, subnet: String, type: Int) = "${provider.id}|$subnet" to type

    fun answer(raw: String, host: String, type: Int, subnet: String): List<String>? = runCatching {
        val json = JsonParser.parseString(raw).asJsonObject
        val q = json["Question"].asJsonObject
        require(q["type"].asInt == type && q["name"].asString.trimEnd('.').equals(host, true))
        require(!json["TC"].asBoolean && json["edns_client_subnet"].asString == subnet)
        val status = json["Status"].asInt
        require(status == 0 || status == 3)
        if (status == 3) return emptyList()
        val records = json.getAsJsonArray("Answer")?.map { it.asJsonObject }.orEmpty()
        val aliases = records.filter { it["type"].asInt == 5 }.associate {
            it["name"].asString.trimEnd('.').lowercase() to it["data"].asString.trimEnd('.').lowercase()
        }
        var name = host.lowercase()
        val names = mutableSetOf(name)
        while (true) { name = aliases[name] ?: break; require(names.add(name)) }
        val typed = records.filter { it["type"].asInt == type && it["name"].asString.trimEnd('.').lowercase() in names }
        val ips = typed.mapNotNull { ReportAddress.literal(it["data"].asString) }
            .filter { (':' in it) == (type == 28) }.distinct()
        require(ips.size == typed.size)
        ips
    }.getOrNull()

    private suspend fun guarded(work: suspend () -> List<String>?): List<String>? = try {
        withTimeoutOrNull(5000L) { work() }
    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }

    suspend fun resolve(host: String, source: QuerySource, confirmed: Map<Pair<String, Int>, List<String>> = emptyMap()): ReportSection = coroutineScope {
        val local = async { guarded { source.addresses(host) }.orEmpty() }
        val limit = Semaphore(5)
        suspend fun query(provider: Provider, subnet: String, type: Int) = limit.withPermit {
            guarded {
                val url = provider.endpoint.toHttpUrl().newBuilder()
                    .addQueryParameter("name", host)
                    .addQueryParameter("type", if (type == 1) "A" else "AAAA")
                    .addQueryParameter("edns_client_subnet", subnet).build()
                source.getJson(url.toString(), limit = 32 * 1024L, followRedirects = false)
                    ?.let { answer(it, host, type, subnet) }
            }
        }
        val jobs = if (!publicName(host)) emptyList() else views.values.flatMap { subnet ->
            listOf(1, 28).map { type -> async {
                val cached = providers.mapNotNull { provider ->
                    confirmed[cacheKey(provider, subnet, type)]?.let { provider to it }
                }
                if (cached.any { it.second.isNotEmpty() }) {
                    cached.filter { it.second.isNotEmpty() }.map { (provider, ips) -> cacheKey(provider, subnet, type) to ips }
                } else {
                    val unknown = providers.filterNot { provider -> confirmed.containsKey(cacheKey(provider, subnet, type)) }
                    val tasks = unknown.map { provider -> async { provider to query(provider, subnet, type) } }
                    val raced = mutableListOf<Pair<Provider, List<String>?>>()
                    var positive = false
                    for (task in tasks) {
                        val (provider, result) = task.await()
                        raced += provider to result
                        if (result != null && result.isNotEmpty()) {
                            positive = true
                            tasks.filterNot { it === task }.forEach { it.cancel() }
                            break
                        }
                    }
                    val usable = if (positive) raced.filter { it.second?.isNotEmpty() == true } else raced.filter { it.second != null }
                    cached.filter { it.second.isEmpty() }.map { (provider, ips) -> cacheKey(provider, subnet, type) to ips } +
                        usable.map { (provider, ips) -> cacheKey(provider, subnet, type) to requireNotNull(ips) }
                }
            } }
        }
        val answers = jobs.awaitAll().flatten()
        val positives = answers.toMap()
        val expected = (views.size * 2 * providers.size)
        val addresses = (local.await() + positives.values.flatten()).distinct()
        val notes = when {
            addresses.isEmpty() -> listOf("本次未取得解析结果")
            positives.size != expected -> listOf("部分 DNS 查询未完成")
            else -> emptyList()
        }
        ReportSection(host, notes, addresses.map { ReportRow(it) }, positives)
    }
}
