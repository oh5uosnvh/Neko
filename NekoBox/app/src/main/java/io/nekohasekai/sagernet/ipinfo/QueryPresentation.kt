package io.nekohasekai.sagernet.ipinfo

import java.util.Locale

internal fun countryName(code: String): String = if (code.isBlank()) "" else
    Locale("", code).getDisplayCountry(Locale.SIMPLIFIED_CHINESE)

/** Fields that a basic-only fallback is allowed to expose. Empty values have no row. */
internal fun AddressReport.basicOnlyRows(): List<Pair<String, String>> {
    val place = listOf(countryName(country), city).filter(String::isNotBlank).joinToString(" ")
    return listOf("地区" to place, "ASN" to asn, "组织" to org).filter { it.second.isNotBlank() }
}

internal fun AddressReport.showExtraFacts(manual: Boolean) = !basicOnly && (!manual || country != "CN")

internal fun addressSection(detail: String, raw: List<String>): ReportSection {
    val rows = raw.mapNotNull(ReportAddress::literal).distinct().map { ReportRow(it) }
    return ReportSection(detail, if (rows.isEmpty()) listOf("本次未取得解析结果") else emptyList(), rows)
}
