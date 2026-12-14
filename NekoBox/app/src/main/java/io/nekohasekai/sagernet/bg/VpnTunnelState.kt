package io.nekohasekai.sagernet.bg

/** Serializes descriptor ownership with startup, core handover and service invalidation. */
internal class VpnTunnelState {
    interface Descriptor : AutoCloseable {
        /** The caller owns the returned duplicate, never the Android session descriptor. */
        fun duplicate(): Int
    }

    private enum class Phase { Idle, Starting, HandedOff, Ready, Replacing, ReplacementHandedOff }

    @Volatile
    private var phase = Phase.Idle
    private var descriptor: Descriptor? = null

    val isEstablished: Boolean get() = when (phase) {
        Phase.Ready, Phase.Replacing, Phase.ReplacementHandedOff -> true
        else -> false
    }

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

    /** The service retains the Android descriptor; native takes ownership of a duplicate. */
    @Synchronized
    fun establish(open: () -> Descriptor): Int {
        check(phase == Phase.Starting) { "No VPN startup is awaiting a TUN" }
        val acquired = open()
        try {
            val fd = acquired.duplicate()
            check(fd >= 0) { "Invalid Android TUN descriptor" }
            descriptor = acquired
            phase = Phase.HandedOff
            return fd
        } catch (failure: Throwable) {
            runCatching { acquired.close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    /** Call only once the previous core has fully stopped reading from the TUN. */
    @Synchronized
    fun beginReplacement() {
        check(phase == Phase.Ready && descriptor != null) { "No retained VPN to replace" }
        phase = Phase.Replacing
    }

    @Synchronized
    fun handOffReplacement(): Int {
        check(phase == Phase.Replacing) { "No VPN replacement is awaiting a TUN" }
        val fd = checkNotNull(descriptor).duplicate()
        check(fd >= 0) { "Invalid Android TUN descriptor" }
        phase = Phase.ReplacementHandedOff
        return fd
    }

    /** Allow a rollback core to attach after the failed replacement has been closed. */
    @Synchronized
    fun retryReplacement() {
        check(phase == Phase.ReplacementHandedOff || phase == Phase.Replacing)
        phase = Phase.Replacing
    }

    /** Call only after native Start() returned successfully and startup is still current. */
    @Synchronized
    fun confirm(): Boolean {
        if (phase != Phase.HandedOff && phase != Phase.ReplacementHandedOff) return false
        phase = Phase.Ready
        return true
    }

    @Synchronized
    fun reset() {
        phase = Phase.Idle
        val acquired = descriptor
        descriptor = null
        acquired?.close()
    }
}
