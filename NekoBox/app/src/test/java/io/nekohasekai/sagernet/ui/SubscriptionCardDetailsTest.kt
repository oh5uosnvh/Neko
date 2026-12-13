package io.nekohasekai.sagernet.ui

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionCardDetailsTest {
    private val utc = ZoneId.of("UTC")
    private val expiry = Instant.parse("2026-06-04T01:00:00Z").epochSecond
    private val gb = 1024L * 1024 * 1024

    @Test fun rawUsageUsesTotalAndExpiryOnOneLine() {
        val used = (12.33 * gb).toLong()
        val total = 300 * gb
        val details = SubscriptionCardDetails.from(
            "upload=$gb; download=${used - gb}; total=$total; expire=$expiry", null, null, null, utc,
        )
        assertEquals(used, details.used)
        assertEquals(total, details.total)
        assertEquals("12.33 GB", SubscriptionCardDetails.compactBytes(used, spaced = true))
        assertEquals("300GB", SubscriptionCardDetails.compactBytes(total))
        assertEquals("2026-6-4", details.expiry)
    }

    @Test fun structuredQuotaWorksWithZeroUseOrZeroRemaining() {
        val fresh = SubscriptionCardDetails.from(null, 0, 300 * gb, null, utc)
        assertEquals(0L, fresh.used)
        assertEquals(300 * gb, fresh.total)
        val spent = SubscriptionCardDetails.from(null, 300 * gb, 0, null, utc)
        assertEquals(spent.used, spent.total)
        val over = SubscriptionCardDetails.from("upload=${2 * gb}; total=$gb", null, null, null, utc)
        assertEquals(gb, over.total)
    }

    @Test fun malformedCountersDoNotHideValidExpiryOrOverflow() {
        val invalid = SubscriptionCardDetails.from("upload=oops; total=-1; expire=$expiry", null, null, null, utc)
        assertEquals(0L, invalid.used)
        assertNull(invalid.total)
        assertEquals("2026-6-4", invalid.expiry)
        val overflowing = SubscriptionCardDetails.from("upload=${Long.MAX_VALUE}; download=42", null, null, null, utc)
        assertEquals(Long.MAX_VALUE, overflowing.used)
    }

    @Test fun datesFollowCalendarDayInDeviceZone() {
        val west = ZoneId.of("America/Los_Angeles")
        val details = SubscriptionCardDetails.from("expire=0", null, null, expiry.toInt(), west)
        assertEquals("2026-6-3", details.expiry)
        assertEquals("06-03", SubscriptionCardDetails.updated(expiry, west))
        assertEquals("-", SubscriptionCardDetails.updated(0, west))
    }
}
