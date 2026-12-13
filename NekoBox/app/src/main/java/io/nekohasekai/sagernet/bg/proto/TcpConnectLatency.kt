package io.nekohasekai.sagernet.bg.proto

import java.net.InetSocketAddress
import java.net.Socket

/** DNS and worker dispatch consume budget but neither is a TCP connect RTT. */
internal suspend fun tcpConnectLatency(socket: Socket, target: InetSocketAddress, budget: LatencyBudget, nowMs: () -> Long): Int = socket.use {
    latencyBlocking({ runCatching { socket.close() } }) {
        val timeout = budget.remainingMs()
        val start = nowMs()
        socket.connect(target, timeout)
        (nowMs() - start).toInt()
    }
}
