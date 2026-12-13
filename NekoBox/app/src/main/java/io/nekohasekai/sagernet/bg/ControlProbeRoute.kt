package io.nekohasekai.sagernet.bg

/** Per bound service. Selector callbacks, the service main thread and Binder workers share this fence. */
internal class ControlProbeRoute {
    private var serial = 0L
    private var profile = 0L
    private var confirmed = false

    @Synchronized fun begin(id: Long): Long {
        profile = id
        confirmed = false
        return ++serial
    }

    @Synchronized fun isLatest(ticket: Long) = ticket == serial

    @Synchronized fun confirm(ticket: Long): Boolean {
        if (ticket != serial) return false
        confirmed = true
        return true
    }

    @Synchronized fun session(selected: Long, connected: Boolean, tunnelReady: Boolean): Long =
        if (connected && tunnelReady && confirmed && selected > 0 && selected == profile) serial else 0L
}
