package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.fmt.tunnelInboundCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnTunnelStateTest {
    @Test fun startingCoreWithoutAndroidInterfaceIsNotVpnReady() {
        val tunnel = VpnTunnelState()
        tunnel.begin()
        assertFalse(tunnel.confirm())
        assertFalse(tunnel.isEstablished)
    }

    @Test fun requiresBothDescriptorAndNativeStartupAndRejectsDuplicateCallbacks() {
        val tunnel = VpnTunnelState()
        tunnel.begin()
        assertThrows(IllegalStateException::class.java) { tunnel.handOff { error("establish failed") } }
        assertThrows(IllegalStateException::class.java) { tunnel.handOff { -1 } }
        assertFalse(tunnel.confirm())
        assertEquals(7, tunnel.handOff { 7 })
        assertFalse(tunnel.isEstablished)
        assertThrows(IllegalStateException::class.java) { tunnel.handOff { throw AssertionError() } }
        assertTrue(tunnel.confirm())
        assertTrue(tunnel.isEstablished)
        tunnel.reset()
        assertFalse(tunnel.isEstablished)
        assertFalse(tunnel.confirm())
        assertThrows(IllegalStateException::class.java) { tunnel.handOff { throw AssertionError() } }
    }

    @Test fun revokeBetweenDescriptorHandoffAndNativeStartPreventsReady() {
        val tunnel = VpnTunnelState()
        tunnel.begin()
        tunnel.handOff { 7 }
        tunnel.reset()
        assertFalse(tunnel.confirm())
        tunnel.begin()
        tunnel.handOff { 8 }
        assertTrue(tunnel.confirm())
    }

    private class FakeDescriptor(private var next: Int = 7) : VpnTunnelState.Descriptor {
        var closes = 0
            private set

        override fun duplicate(): Int {
            check(closes == 0)
            return next++
        }

        override fun close() { closes++ }
    }

    @Test fun replacementAndRollbackKeepTheOriginalDescriptor() {
        val tunnel = VpnTunnelState()
        val descriptor = FakeDescriptor()
        tunnel.begin()
        assertEquals(7, tunnel.establish { descriptor })
        assertTrue(tunnel.confirm())
        assertThrows(IllegalStateException::class.java) { tunnel.handOffReplacement() }
        tunnel.beginReplacement()
        assertTrue(tunnel.isEstablished)
        assertEquals(8, tunnel.handOffReplacement())
        assertThrows(IllegalStateException::class.java) { tunnel.handOffReplacement() }
        tunnel.retryReplacement()
        assertFalse(tunnel.confirm())
        assertEquals(9, tunnel.handOffReplacement())
        assertTrue(tunnel.confirm())
        assertEquals(0, descriptor.closes)
        tunnel.reset()
        tunnel.reset()
        assertEquals(1, descriptor.closes)
    }

    @Test fun revokePreventsPendingReplacementAndLateConfirmation() {
        val tunnel = VpnTunnelState()
        val descriptor = FakeDescriptor()
        tunnel.begin()
        tunnel.establish { descriptor }
        assertTrue(tunnel.confirm())
        tunnel.beginReplacement()
        tunnel.reset()
        assertFalse(tunnel.isEstablished)
        assertFalse(tunnel.confirm())
        assertThrows(IllegalStateException::class.java) { tunnel.handOffReplacement() }
        assertThrows(IllegalStateException::class.java) { tunnel.retryReplacement() }
        assertEquals(1, descriptor.closes)
    }

    @Test fun invalidInitialDuplicateReleasesItsOwner() {
        val tunnel = VpnTunnelState()
        val descriptor = FakeDescriptor(-1)
        tunnel.begin()
        assertThrows(IllegalStateException::class.java) { tunnel.establish { descriptor } }
        assertFalse(tunnel.confirm())
        assertEquals(1, descriptor.closes)
        tunnel.reset()
        assertEquals(1, descriptor.closes)
    }

    @Test fun finalConfigDetectsMissingAndDuplicateTunButLeavesMalformedJsonToDecoder() {
        assertEquals(0, """{"inbounds":[{"type":"mixed"}]}""".tunnelInboundCount())
        assertEquals(0, """{"outbounds":[{"type":"tun"}]}""".tunnelInboundCount())
        assertEquals(1, """{"inbounds":[{"type":"tun"},{"type":"mixed"}]}""".tunnelInboundCount())
        assertEquals(2, """{"inbounds":[{"type":"tun"},{"type":"tun"}]}""".tunnelInboundCount())
        assertNull("""{"inbounds""".tunnelInboundCount())
    }
}
