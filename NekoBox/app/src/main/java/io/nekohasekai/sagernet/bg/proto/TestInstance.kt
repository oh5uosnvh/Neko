package io.nekohasekai.sagernet.bg.proto

import android.os.Trace
import io.nekohasekai.sagernet.bg.GuardedProcessPool
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.ConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
import java.io.IOException

/** A single-worker ephemeral sing-box instance. Teardown completes before the next profile. */
class TestInstance(
    profile: ProxyEntity,
    private val link: String,
    private val timeout: Int,
    private val environment: ConfigBuildEnvironment = AndroidConfigBuildEnvironment,
) : BoxInstance(profile) {

    suspend fun doTest(): Int = runTest(controlProbe = false)

    internal suspend fun doBatchTest(): Int = runTest(controlProbe = false, batchProbe = true)

    /** Preserve native error codes before gomobile flattens the error chain. */
    internal suspend fun doControlTest(cancellation: libcore.LatencyCancellation): Int =
        runTest(controlProbe = true, suppliedCancellation = cancellation)

    private suspend fun runTest(
        controlProbe: Boolean,
        suppliedCancellation: libcore.LatencyCancellation? = null,
        batchProbe: Boolean = false,
    ): Int = withContext(Dispatchers.IO) {
        val fatal = CompletableDeferred<IOException>()
        processes = GuardedProcessPool { fatal.complete(it) }
        try {
            coroutineScope {
                val monitor = launch { throw fatal.await() }
                try {
                    ensureActive()
                    val cancellation = suppliedCancellation ?: Libcore.newLatencyCancellation()
                    try {
                        withLatencyStartupBudget(
                            timeoutMs = timeout,
                            startupTimeoutMs = LATENCY_STARTUP_TIMEOUT_MS,
                            nowMs = android.os.SystemClock::elapsedRealtime,
                            startup = {
                                prepareConfig()
                                latencyBlocking(cancellation::cancel, interactive = controlProbe) {
                                    traced("NekoPro.latency.createBox") {
                                        box = Libcore.newTestSingBoxInstanceCancellable(config.config, LocalResolverImpl, cancellation)
                                    }
                                    traced("NekoPro.latency.startBox") { this@TestInstance.launch() }
                                }
                                if (processes.processCount > 0) delay(500) // plugin bind time is not probe RTT/budget
                            },
                        ) { budget ->
                            latencyBlocking(cancellation::cancel, interactive = controlProbe) {
                                traced("NekoPro.latency.probe") {
                                    when {
                                        controlProbe -> box.measureControlLatency(link, budget.remainingMs(), cancellation)
                                        batchProbe -> Libcore.batchUrlTestCancellable(box, link, budget.remainingMs(), cancellation)
                                        else -> Libcore.urlTestCancellable(box, link, budget.remainingMs(), cancellation)
                                    }
                                }
                            }
                        }
                    } finally {
                        cancellation.cancel()
                    }
                } finally {
                    monitor.cancel()
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (isBoxInitialized) traced("NekoPro.latency.closeBox") {
                    runCatching { box.close() }.onFailure { Logs.w(it) }
                }
                for (instance in externalInstances.values) {
                    runCatching { instance.close() }.onFailure { Logs.w(it) }
                }
                processes.closeAndJoin()
                deleteCacheFiles()
            }
        }
    }

    override fun buildConfig() {
        traced("NekoPro.latency.buildConfig") { config = buildConfig(profile, forTest = true, environment = environment) }
    }

    override suspend fun loadConfig() {
        traced("NekoPro.latency.createBox") {
            box = Libcore.newTestSingBoxInstance(config.config, LocalResolverImpl)
        }
    }

    private inline fun <T> traced(section: String, block: () -> T): T {
        Trace.beginSection(section)
        return try { block() } finally { Trace.endSection() }
    }
}
