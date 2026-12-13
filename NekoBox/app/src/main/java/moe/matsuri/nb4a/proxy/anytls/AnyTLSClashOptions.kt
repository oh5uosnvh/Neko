package moe.matsuri.nb4a.proxy.anytls

internal fun AnyTLSBean.readClashRealityOptions(raw: Any) {
    require(raw is Map<*, *>) { "AnyTLS reality-opts must be a mapping" }
    for ((key, value) in raw) {
        if (value == null) continue
        when (key?.toString()?.replace('_', '-')) {
            "public-key" -> {
                require(value is String) { "AnyTLS Reality public-key must be a string" }
                realityPubKey = value.trim()
            }
            "short-id" -> {
                require(value is String) { "AnyTLS Reality short-id must be a quoted string" }
                realityShortId = value.trim()
            }
        }
    }
    require(!realityPubKey.isNullOrBlank()) { "AnyTLS reality-opts requires a public-key" }
}
