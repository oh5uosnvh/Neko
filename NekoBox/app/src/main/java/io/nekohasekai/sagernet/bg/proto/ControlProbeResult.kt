package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.R
import libcore.Libcore

internal enum class ControlProbeFailure(val code: Int, val label: Int) {
    UNAVAILABLE(Libcore.ControlProbeUnavailable, R.string.unavailable),
    TIMEOUT(Libcore.ControlProbeTimeout, R.string.connection_test_timeout),
    RESET(Libcore.ControlProbeReset, R.string.connection_test_reset),
    REFUSED(Libcore.ControlProbeRefused, R.string.connection_test_refused),
    DNS(Libcore.ControlProbeDNS, R.string.vpn_bar_latency_dns),
    CLOSED(Libcore.ControlProbeClosed, R.string.vpn_bar_latency_closed),
    CANCELED(Libcore.ControlProbeCanceled, R.string.vpn_bar_latency_canceled),
    NETWORK_READY_TIMEOUT(-8, R.string.vpn_bar_latency_network_timeout);

    companion object {
        fun fromResult(result: Int): ControlProbeFailure? = if (result >= 0) null
            else entries.firstOrNull { it.code == result } ?: UNAVAILABLE
    }
}
