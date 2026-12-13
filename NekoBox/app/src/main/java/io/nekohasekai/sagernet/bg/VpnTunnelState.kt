package io.nekohasekai.sagernet.bg

/** Android has handed over a TUN FD only after establish() and detachFd() both succeed. */
internal class VpnTunnelState {
    private enum class Phase { Idle, Starting, HandedOff, Ready }

    @Volatile
    private var phase = Phase.Idle

    val isEstablished: Boolean get() = phase == Phase.Ready

    @Synchronized
    fun begin() {
        check(phase == Phase.Idle)
        phase = Phase.Starting
    }

    // The callback is synchronous inside box.Start(). Serialize it with invalidation, so a
    // duplicate callback cannot establish a second Android interface and replace the first one.
    @Synchronized
    fun handOff(open: () -> Int): Int {
        check(phase == Phase.Starting) { "No VPN startup is awaiting a TUN" }
        val fd = open()
        check(fd >= 0) { "Invalid Android TUN descriptor" }
        phase = Phase.HandedOff
        return fd
    }

    /** Call only after native Start() returned successfully and startup is still current. */
    @Synchronized
    fun confirm(): Boolean {
        if (phase != Phase.HandedOff) return false
        phase = Phase.Ready
        return true
    }

    @Synchronized
    fun reset() {
        phase = Phase.Idle
    }
}
