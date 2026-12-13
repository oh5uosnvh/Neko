package io.nekohasekai.sagernet.backup

/** Ignore obsolete preference keys when reading and writing version 1 archives. */
internal object RetiredBandwidthSettings {
    private val keys = setOf(
        "speedTestMode",
        "speedTestTimeoutMs",
        "speedTestServerListURL",
        "speedTestFallbackServerListURL",
        "simpleDownloadURL",
    )

    fun contains(key: String): Boolean = key in keys
}
