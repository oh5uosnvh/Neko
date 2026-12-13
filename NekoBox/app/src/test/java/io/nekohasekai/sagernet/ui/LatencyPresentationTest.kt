package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LatencyPresentationTest {

    @Test fun timeoutSettingNamesAndEndpointNamesAreNotElapsedDeadlines() {
        for (message in listOf(
            // Actual dnspolicy.NewTransport configuration validation, before any dial.
            "create service: DNS attempt timeout must be 1ms..30s",
            "decode config: dns.servers[0].timeout: invalid duration",
            "lookup timeout.example: no such host",
            "json: unknown field \"timeout\"", "invalid connect timeout: -1",
        )) assertEquals(message, LatencyFailure.UNAVAILABLE, LatencyFailure.fromSavedError(message))
    }

    @Test fun wrappedNetworkErrorsAndBudgetExpiryRemainTimeouts() {
        for (message in listOf(
            "timeout", "Latency test timed out", "Get [REDACTED]: dial tcp: i/o timeout",
            "Get [REDACTED]: net/http: TLS handshake timeout", "http2: timeout awaiting response headers",
            "dial tcp: connect: connection timed out", "timeout: no recent network activity",
            "dial: timeout: handshake did not complete in time",
        )) assertEquals(message, LatencyFailure.TIMEOUT, LatencyFailure.fromSavedError(message))
    }

    @Test fun oldAndNewErrorsUseOnlyStandardLabels() {
        for (message in listOf("超时", "Zaman Aşımı", "context deadline exceeded", "i/o timeout", "ETIMEDOUT")) {
            assertEquals(message, LatencyFailure.TIMEOUT, LatencyFailure.fromSavedError(message))
        }
        for (message in listOf("read: connection reset by peer", "ECONNRESET (Connection reset by peer)")) {
            assertEquals(message, LatencyFailure.CONNECTION_RESET, LatencyFailure.fromSavedError(message))
        }
        for (message in listOf(null, "", "DNS parse failure", "lookup example: NXDOMAIN", "域名不存在", "Connection refused", "plugin missing")) {
            assertEquals(message, LatencyFailure.UNAVAILABLE, LatencyFailure.fromSavedError(message))
        }
    }
}
