package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.*
import org.junit.Test

class QueryResultCacheTest {
    @Test fun attributionFailuresAndEmptyDnsAnswersAreNotCacheable() {
        assertFalse(ReportSection(rows = listOf(ReportRow("8.8.8.8"))).isCompleteAttribution())
        assertFalse(ReportSection().isCompleteAttribution())
        val report = AddressReport("8.8.8.8", "US", "", "", "", "", "", "", null, "")
        assertTrue(ReportSection(rows = listOf(ReportRow("8.8.8.8", attribution = report))).isCompleteAttribution())
    }
    @Test fun echoOnlyResultsAndExpiredRoutesAreRetried() {
        val echo = AddressReport.parse("""{"ip":"1.1.1.1"}""", null)!!
        assertFalse(ReportSection(rows = listOf(ReportRow(echo.ip, echo))).isCompleteAttribution())
        var now = 0L
        val cache = QueryResultCache { now }; val route = QueryRoute(42L, 1L)
        val initial = cache.forRoute(route)
        now = 59_999L; assertSame(initial, cache.forRoute(route))
        now++; assertNotSame(initial, cache.forRoute(route))
    }

    @Test fun reportSectionsOnlyBelongToCurrentRoute() {
        val cache = QueryResultCache(); val a = QueryRoute(11, 1, 1); val b = a.copy(profileId = 12)
        val saved = cache.forRoute(a).apply {
            exit = addressSection("", listOf("8.8.8.8")); entry = addressSection("", listOf("1.1.1.1"))
        }
        assertSame(saved, cache.forRoute(a.copy()))
        val fresh = cache.forRoute(b)
        saved.entry = addressSection("", listOf("4.4.4.4")) // late callback cannot populate the new route
        assertNull(fresh.entry); assertNull(fresh.exit)
        assertNotSame(saved, cache.forRoute(a)); assertNotSame(cache.forRoute(a), cache.forRoute(a.copy(revision = 3)))
        val wifi = QueryRoute(null, 1, 4); val mobile = QueryRoute(null, 2, 4)
        assertNotSame(cache.forRoute(a), cache.forRoute(wifi)); assertNotSame(cache.forRoute(wifi), cache.forRoute(mobile))
        assertNotSame(cache.forRoute(null), cache.forRoute(null))
    }
}
