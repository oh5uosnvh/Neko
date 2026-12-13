package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.group.GroupHostMapping

/** Apply Hosts to the socket fields after the outbound's protocol options and custom merge.
 * A custom server still takes precedence over the bean's server; map that effective address,
 * never restore the bean's different original address over it. */
internal fun applyTextAliasDialTargets(
    config: MutableMap<String, Any?>,
    hosts: Map<String, List<String>>,
    endpoint: Boolean,
) {
    val server = config["server"] as? String
    if (server != null) {
        val target = GroupHostMapping.textAliasTarget(server, hosts)
        if (target != null) {
            config["server"] = target
            GroupHostMapping.dnsIdentity(server)?.let { preserveImplicitIdentity(config, it) }
        }
    }
    if (endpoint) {
        val peers = config["peers"] as? List<*>
        if (peers != null) config["peers"] = peers.map { peer ->
            val source = (peer as? Map<*, *>)?.get("address") as? String ?: return@map peer
            val target = GroupHostMapping.textAliasTarget(source, hosts) ?: return@map peer
            peer.toMutableMap().apply { put("address", target) }
        }
    }
}

private fun preserveImplicitIdentity(config: MutableMap<String, Any?>, identity: String) {
    fun fields(value: Any?): MutableMap<String, Any?>? = (value as? Map<*, *>)?.entries
        ?.associateTo(linkedMapOf()) { it.key.toString() to it.value }
    fun MutableMap<String, Any?>.defaultText(key: String, value: String) {
        if (this[key] == null || (this[key] as? String)?.isBlank() == true) this[key] = value
    }
    val tls = fields(config["tls"])
    if (tls?.get("enabled") == true) {
        tls.defaultText("server_name", identity)
        config["tls"] = tls
    }
    if (config["tls"] == true || config["type"] == "masque") config.defaultText("server_name", identity)
    val authority = (config["server_port"] as? Number)?.toInt()?.let { "$identity:$it" } ?: identity
    val transport = fields(config["transport"])
    when (transport?.get("type")) {
        "ws" -> {
            val headers = fields(transport["headers"]) ?: linkedMapOf()
            if (headers.keys.none { it.equals("Host", ignoreCase = true) }) headers["Host"] = authority
            transport["headers"] = headers
        }
        "http" -> if (tls?.get("enabled") != true && (transport["host"] as? List<*>)?.isNotEmpty() != true &&
            (transport["host"] as? String).isNullOrBlank()) transport["host"] = listOf(identity)
        "httpupgrade" -> if (tls?.get("enabled") != true) transport.defaultText("host", authority)
    }
    if (transport != null) config["transport"] = transport
}
