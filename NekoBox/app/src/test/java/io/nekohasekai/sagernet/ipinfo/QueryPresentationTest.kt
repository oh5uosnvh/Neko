package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.*
import org.junit.Test

class QueryPresentationTest {
    @Test fun onlyManualMainlandResultsOmitTheFourFacts() {
        val mainland = AddressReport.parse("""{"ip":"1.1.1.1","location":{"country":"CN"},"native":{"regCountry":"US"}}""", null)!!
        assertFalse(mainland.showExtraFacts(true)); assertTrue(mainland.showExtraFacts(false))
        for (cc in listOf("US", "HK", "", "TW")) assertTrue(mainland.copy(country = cc, registered = "CN").showExtraFacts(true))
    }

    @Test fun typeLabelsDoNotAssumeResidentialFromIspOrMissingData() {
        val report = AddressReport.parse("""{"ip":"1.1.1.1","basic_only":true}""", null)!!
        for ((value, label) in mapOf("hosting" to "机房", "datacenter" to "机房", "residential" to "家宽",
            "ISP" to "ISP", "pseudo" to "伪家宽", "mobile" to "移动网络", "business" to "企业",
            "" to "未知", "other" to "未知")) {
            assertEquals(label, report.copy(type = value).typeLabel())
        }
    }

    @Test fun basicOnlyRowsExposeOnlyObtainedBasicAttribution() {
        val fallback = AddressReport("1.1.1.1", "US", "", "", "Cloudflare", "CN", "native", "hosting", true, "").copy(basicOnly = true)
        assertEquals(listOf("地区" to "美国", "组织" to "Cloudflare"), fallback.basicOnlyRows())
        assertFalse(fallback.showExtraFacts(manual = false))

        val ipOnly = fallback.copy(country = "", org = "", registered = "CN", native = "native", type = "hosting", listed = true)
        assertTrue(ipOnly.basicOnlyRows().isEmpty())
    }
}
