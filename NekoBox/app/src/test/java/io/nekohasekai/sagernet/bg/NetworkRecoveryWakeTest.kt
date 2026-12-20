package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkRecoveryWakeTest {
    @Test fun screenOnWakeCallsNativeWakeAndResetsImmediately() = runTest {
        val events = mutableListOf<String>()
        val recovery = NetworkRecovery<Int>(this, { currentTime }, { true }, { true }) {
            events += "reset@$currentTime"
            true
        }
        recovery.network(1, "wlan0")
        recovery.started()
        recovery.idle(true) { events += "pause=$it" }
        recovery.screenOn { events += "native-wake" }
        advanceUntilIdle()
        assertEquals(listOf("pause=true", "native-wake", "reset@0"), events)
    }
}
