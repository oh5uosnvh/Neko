package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.utils.UnderlaySnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkRecoveryTest {
    private class Device(val scope: TestScope, val resetDuration: Long = 0) {
        val snapshot = UnderlaySnapshot<Int>()
        val resets = mutableListOf<Long>()
        val pause = mutableListOf<Boolean>()
        var networkEnabled = true
        var wakeEnabled = false
        val recovery = NetworkRecovery<Int>(scope, { scope.currentTime }, { networkEnabled }, { wakeEnabled }) {
            resets += scope.currentTime
            delay(resetDuration)
            true
        }
        fun available(n: Int, initial: String? = null) = emit(snapshot.available(n, initial))
        fun link(n: Int, name: String?) = emit(snapshot.properties(n, name))
        fun lost(n: Int) = emit(snapshot.lost(n))
        private fun emit(changed: Boolean) { if (changed) recovery.network(snapshot.network, snapshot.name) }
        fun idle(value: Boolean) = recovery.idle(value) { pause += it }
        fun connected() { available(101); link(101, "wlan0"); recovery.started() }
    }

    @Test fun missingIndexOnNamedUnderlayCanRecoverWithoutAnotherAndroidEvent() = runTest {
        val d = Device(this)
        val s = d.snapshot
        s.available(101, null)
        d.recovery.started()
        s.properties(101, "wlan0")
        d.recovery.network(s.network, s.resolveIndex(0))
        assertEquals(0L, d.recovery.probeNetwork.value)
        assertEquals(250L, s.retryDelayMs)
        assertFalse(s.properties(101, "wlan0")) // no new snapshot to dispatch
        repeat(10) { s.resolveIndex(0) }
        assertEquals(5_000L, s.retryDelayMs)
        d.recovery.network(s.network, s.resolveIndex(9))
        assertTrue(d.recovery.probeNetwork.value > 0)
        assertFalse(s.needsIndex)
        assertTrue(d.resets.isEmpty()) // first usable path, same core
        s.properties(101, "wlan1"); s.resolveIndex(0)
        s.lost(101)
        assertFalse(s.needsIndex)
        assertNull(s.resolveIndex(9))
    }

    @Test fun lossThenReconnectSameNameWaitsForLinkAndResetsOnce() = runTest {
        val d = Device(this); d.connected()
        d.lost(101); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.available(102); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.link(102, "wlan0"); advanceUntilIdle()
        assertEquals(1, d.resets.size)
        // A confirmed loss matters even when Android reports the same network again.
        d.lost(102); d.available(102, "wlan0"); advanceUntilIdle()
        assertEquals(2, d.resets.size)
    }

    @Test fun makeBeforeBreakSameNameIgnoresLateEventsAndDuplicates() = runTest {
        val d = Device(this); d.connected()
        d.available(102); d.lost(101); d.link(101, "rmnet0"); d.link(102, "wlan0")
        repeat(100) { d.available(102); d.link(102, "wlan0") }
        advanceUntilIdle()
        assertEquals(1, d.resets.size)
        assertEquals(0L, d.resets.first())
        assertEquals(102, d.snapshot.network); assertEquals("wlan0", d.snapshot.name)
    }

    @Test fun missingPropertiesAreNotALossButInterfaceRenameIsAChange() = runTest {
        val d = Device(this); d.connected()
        d.link(101, null); d.link(101, "wlan0"); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.link(101, "rmnet0"); advanceUntilIdle(); assertEquals(1, d.resets.size)
    }

    @Test fun idleEdgesAlwaysReachCoreAndWakeResetIsOptIn() = runTest {
        val d = Device(this); d.connected()
        d.idle(false); d.idle(true); d.idle(true); d.idle(false); d.idle(false)
        advanceUntilIdle(); assertEquals(listOf(true, false), d.pause); assertTrue(d.resets.isEmpty())
        d.networkEnabled = false; d.wakeEnabled = true; d.idle(true); d.idle(false); d.idle(false)
        advanceUntilIdle(); assertEquals(1, d.resets.size)
    }

    @Test fun wakeAndReconnectDuringDozeCoalesceWithBurstyChanges() = runTest {
        val d = Device(this); d.connected(); d.wakeEnabled = true
        d.idle(true); d.available(102, "rmnet0"); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.idle(false); advanceTimeBy(100); d.available(103, "wlan0"); advanceUntilIdle()
        assertEquals(listOf(0L, 600L), d.resets)
        repeat(12) { d.available(200 + it, "wlan0"); advanceTimeBy(100) }; advanceUntilIdle()
        assertTrue(d.resets.size >= 2)
    }

    @Test fun lossDuringSettleOrWakeOfflineNeverResetsUntilUsableAgain() = runTest {
        val d = Device(this); d.connected(); d.wakeEnabled = true
        d.available(102, "wlan0"); advanceTimeBy(200); d.lost(102); d.idle(true); d.idle(false)
        advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.available(103); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.link(103, "wlan0"); advanceUntilIdle(); assertEquals(1, d.resets.size)
    }

    @Test fun screenOnWakeResetSkipsDebounceAndCooldown() = runTest {
        val d = Device(this); d.connected(); d.wakeEnabled = true
        d.available(102, "rmnet0")
        advanceTimeBy(100)
        assertTrue(d.resets.isEmpty())
        d.recovery.screenOn()
        advanceUntilIdle()
        assertEquals(listOf(100L), d.resets)
    }

    @Test fun settingOffAndStoppedGenerationNeverReset() = runTest {
        val d = Device(this); d.connected(); d.available(102, "wlan0"); d.networkEnabled = false
        advanceUntilIdle(); d.available(103, "wlan0"); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
        d.networkEnabled = true; d.available(104, "wlan0"); d.recovery.stop()?.join(); advanceUntilIdle()
        d.available(105, "wlan0"); advanceUntilIdle(); assertTrue(d.resets.isEmpty())
    }

    @Test fun firstProbeWaitsForPublishedUnderlayAndCompletionOfStartupReset() = runTest {
        val d = Device(this, resetDuration = 1000)
        val network = d.recovery.probeNetwork
        d.available(101); assertEquals(0L, network.value)
        d.link(101, "wlan0"); d.available(102, "rmnet0"); d.recovery.started()
        assertEquals(0L, network.value); advanceTimeBy(501)
        assertEquals(1, d.resets.size); assertEquals("reset in flight", 0L, network.value)
        advanceUntilIdle(); val first = network.value; assertTrue(first > 0L)
        d.lost(102); assertEquals(0L, network.value)
        d.available(103); assertEquals(0L, network.value)
        d.link(103, "wlan0"); advanceUntilIdle(); assertTrue(network.value > first)
        d.recovery.stop(); assertEquals(0L, network.value)
    }

    @Test fun handoverDuringStartupWaitsForRunningCore() = runTest {
        val d = Device(this); d.available(101, "wlan0"); d.available(102, "rmnet0")
        advanceUntilIdle(); assertTrue(d.resets.isEmpty()); d.recovery.started(); advanceUntilIdle()
        assertEquals(1, d.resets.size)
    }

    @Test fun lastHandoverDuringSlowResetIsNotDroppedOrRunConcurrently() = runTest {
        val d = Device(this, 5000); d.connected(); d.available(102, "rmnet0"); advanceTimeBy(501)
        d.available(103, "wlan0"); advanceUntilIdle(); assertEquals(listOf(500L, 5500L), d.resets)
    }
}
