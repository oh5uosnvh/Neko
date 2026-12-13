package io.nekohasekai.sagernet.ui

/** An effect can finish before FragmentManager closes registration (e.g. animation scale 0). */
internal class PageSlideHandoff(private val onFinished: () -> Unit) {
    private var remaining = 0
    private var committed = false
    private var closed = false

    fun register(): (Boolean) -> Unit {
        if (closed) return {}
        remaining++
        var reported = false
        return finish@{ completed ->
            if (reported || closed) return@finish
            reported = true
            if (!completed) cancel() else {
                remaining--
                dispatchIfReady()
            }
        }
    }

    fun commit() {
        committed = true
        dispatchIfReady()
    }

    fun cancel() {
        closed = true
    }

    private fun dispatchIfReady() {
        if (closed || !committed || remaining != 0) return
        closed = true
        onFinished()
    }
}
