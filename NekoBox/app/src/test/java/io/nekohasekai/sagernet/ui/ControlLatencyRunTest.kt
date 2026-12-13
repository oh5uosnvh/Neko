package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.bg.ControlProbeRoute
import org.junit.Assert.*
import org.junit.Test

class ControlLatencyRunTest {
    private val route = ControlProbeRoute()
    private val ui = ControlLatencyRun<Any>()
    private val binder = Any()
    private var selected = 1L
    private var connected = true
    private var tunnel = true
    private fun live() = route.session(selected, connected, tunnel)
    private fun observe(manual: Boolean = false) = ui.observe(binder, live(), manual)
    private fun beginReady(id: Long): Long {
        selected = id
        return route.begin(id).also { assertTrue(route.confirm(it)) }
    }

    @Test fun selectedAlreadyPersistedBeforeCallbackBStillGetsExactlyOneAutomaticProbe() {
        beginReady(1); val a = checkNotNull(observe())
        selected = 2 // UI tap/DB visible before native ack. Published failure for A is not for B.
        assertFalse(ui.finish(a, binder, live())); assertNull(observe(manual = true))
        val bSession = route.begin(2); assertNull(observe())
        assertTrue(route.confirm(bSession)) // service persisted currentProfile then sent callback
        val b = checkNotNull(observe())
        assertNull(observe()); assertNull(observe(manual = true))
        assertTrue(ui.finish(b, binder, live())) // genuine success OR failure is publishable
        assertNull(observe()); assertNotNull(observe(manual = true))
    }

    @Test fun outOfOrderConfirmAndLateManualResultCannotCrossABA() {
        beginReady(1); val first = checkNotNull(observe(manual = true))
        val b = route.begin(2); val back = route.begin(1)
        assertTrue(route.confirm(back)); assertFalse(route.confirm(b))
        val last = checkNotNull(observe()); assertNotEquals(first.session, last.session)
        assertFalse(ui.finish(first, binder, live())); assertTrue(ui.finish(last, binder, live()))
    }

    @Test fun sameBinderFullRestartOfSameIdWaitsForConnectedAndTun() {
        beginReady(1); val old = checkNotNull(observe())
        route.begin(0); connected = false; assertNull(observe())
        beginReady(1); assertNull(observe()); connected = true; tunnel = false
        assertNull(observe(manual = true)); tunnel = true
        val fresh = checkNotNull(observe()); assertNotEquals(old.session, fresh.session)
        assertFalse(ui.finish(old, binder, live())); assertTrue(ui.finish(fresh, binder, live()))
    }

    @Test fun replacementBinderAndManualRetryOwnTheirResults() {
        beginReady(1); val old = checkNotNull(observe())
        val newBinder = Any(); val fresh = checkNotNull(ui.observe(newBinder, live(), false))
        assertFalse(ui.finish(old, binder, live())); assertTrue(ui.finish(fresh, newBinder, live()))
        val manual = checkNotNull(ui.observe(newBinder, live(), true))
        assertFalse(ui.finish(fresh, newBinder, live())); assertTrue(ui.finish(manual, newBinder, live()))
    }
}
