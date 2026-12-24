package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.ConfigBuildEnvironment

class UrlTest private constructor(
    private val link: String,
    private val timeout: Int,
    private val environment: ConfigBuildEnvironment,
    private val batch: Boolean,
) {
    constructor(link: String, timeout: Int = DataStore.connectionTestTimeoutMs) :
        this(link, timeout, AndroidConfigBuildEnvironment, batch = false)

    suspend fun doTest(profile: ProxyEntity): Int {
        val instance = TestInstance(profile, link, timeout, environment)
        return if (batch) instance.doBatchTest() else instance.doTest()
    }

    companion object {
        /** Each invocation owns a fresh core; never borrow the VPN's protocol sessions. */
        internal suspend fun controlTest(
            profile: ProxyEntity,
            link: String,
            timeout: Int,
            cancellation: libcore.LatencyCancellation,
        ): Int = TestInstance(profile, link, timeout, AndroidConfigBuildEnvironment).doControlTest(cancellation)

        internal fun forBatch(link: String): UrlTest =
            UrlTest(link, DataStore.connectionTestTimeoutMs, UrlTestBuildEnvironment(), batch = true)
    }
}
