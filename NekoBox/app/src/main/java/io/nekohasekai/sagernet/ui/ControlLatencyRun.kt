package io.nekohasekai.sagernet.ui

/** Main-thread only. Session serials are scoped to the binder that issued them. */
internal class ControlLatencyRun<S : Any> {
    class Request<S>(val service: S, val session: Long)
    var current: Request<S>? = null
        private set
    private var running = false

    fun observe(service: S?, session: Long, manual: Boolean): Request<S>? {
        if (service == null || session == 0L) {
            current = null
            running = false
            return null
        }
        val previous = current
        if (previous?.service === service && previous.session == session && (!manual || running)) return null
        running = true
        return Request(service, session).also { current = it }
    }

    fun finish(request: Request<S>, service: S?, liveSession: Long): Boolean {
        if (current !== request || service !== request.service || liveSession != request.session || !running) return false
        running = false
        return true
    }
}
