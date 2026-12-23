package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class LatencyBudgetTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test fun startupDoesNotConsumeNodeProbeBudget() = runBlocking {
        var clock = 100L
        var started = false
        val result = withLatencyStartupBudget(
            timeoutMs = 1500,
            startupTimeoutMs = 5000,
            nowMs = { clock },
            startup = {
                clock += 4000
                started = true
            },
            probe = { budget ->
                assertTrue(started)
                assertEquals(1500, budget.remainingMs())
                clock += 23
                23
            },
        )
        assertEquals(23, result)
    }

    @Test fun startupHasAnIndependentUpperBound() = runBlocking {
        var probeEntered = false
        assertThrows(kotlinx.coroutines.TimeoutCancellationException::class.java) {
            runBlocking {
                withLatencyStartupBudget(
                    timeoutMs = 1000,
                    startupTimeoutMs = 30,
                    nowMs = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
                    startup = { kotlinx.coroutines.delay(1000) },
                    probe = { probeEntered = true; 1 },
                )
            }
        }
        assertFalse(probeEntered)
    }

    @Test fun earlierStagesSpendMillisecondsButAreNotConnectRtt() = runBlocking {
        var clock = 100L
        val socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                assertEquals(13, timeout)
                clock += 7
            }
        }
        val rtt = withLatencyBudget(1500, { clock }) { budget ->
            clock += 1487
            tcpConnectLatency(socket, InetSocketAddress(loopback, 80), budget) { clock }
        }
        assertEquals(7, rtt)
        assertTrue(socket.isClosed)
    }

    @Test fun expiredOrLateSuccessNeverCreatesAnotherTimeoutWindow() {
        var clock = 0L
        val b = LatencyBudget(1) { clock }
        assertEquals(1, b.remainingMs())
        clock++
        assertThrows(SocketTimeoutException::class.java) { b.remainingMs() }
        assertThrows(SocketTimeoutException::class.java) {
            runBlocking { withLatencyBudget<Int>(1234, { clock }) { clock += 1234; 1 } }
        }
    }

    @Test fun cancellationClosesRealPendingConnectAndJoinsIt() = runBlocking {
        // Fill a local accept queue until a kernel connect times out; no external blackhole or DNS.
        ServerSocket(0, 1, loopback).use { listener ->
            val target = InetSocketAddress(loopback, listener.localPort)
            val held = mutableListOf<Socket>()
            try {
                var full = false
                for (n in 1..32) {
                    val s = Socket().also { held.add(it) }
                    try { s.connect(target, 60) } catch (_: SocketTimeoutException) { full = true; break }
                }
                assertTrue("local accept queue never filled", full)
                val entered = CompletableDeferred<Unit>()
                val exited = CompletableDeferred<Unit>()
                val socket = object : Socket() {
                    override fun connect(endpoint: SocketAddress, timeout: Int) {
                        entered.complete(Unit)
                        try { super.connect(endpoint, timeout) } finally { exited.complete(Unit) }
                    }
                }
                val clock = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
                var published = false
                val job = launch {
                    tcpConnectLatency(socket, target, LatencyBudget(15_000, clock), clock)
                    published = true
                }
                withTimeout(3000) { entered.await() }
                kotlinx.coroutines.delay(50)
                assertFalse(exited.isCompleted)
                val start = clock()
                job.cancelAndJoin()
                assertTrue("connect waited for its 15 s timeout", clock() - start < 3000)
                assertTrue(socket.isClosed && exited.isCompleted)
                assertFalse(published)
            } finally { held.forEach { it.close() } }
        }
    }
}
