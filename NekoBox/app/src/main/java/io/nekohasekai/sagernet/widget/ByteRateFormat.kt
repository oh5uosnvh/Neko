package io.nekohasekai.sagernet.widget

import java.text.DecimalFormatSymbols
import java.util.Locale

internal data class VpnRate(val value: String, val unit: String) {
    override fun toString() = "$value $unit"
}

private val rateUnits = arrayOf("kB/s", "MB/s", "GB/s", "TB/s", "PB/s", "EB/s")

internal fun formatVpnRate(bytesPerSecond: Long?, locale: Locale = Locale.getDefault()): VpnRate {
    if (bytesPerSecond == null) return VpnRate("--", rateUnits[0])
    val bytes = bytesPerSecond.coerceAtLeast(0L)
    var divisor = 1_000L
    var unit = 0
    // Choose the SI unit before truncating the display precision.
    while (unit < rateUnits.lastIndex && bytes / divisor >= 1_000) {
        divisor *= 1_000
        unit++
    }
    val whole = bytes / divisor
    val fractionScale = when {
        whole < 10 -> 100
        whole < 100 -> 10
        else -> 1
    }
    val fraction = (bytes % divisor) / (divisor / fractionScale)
    val digits = if (fraction == 0L) {
        whole.toString()
    } else {
        val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        val decimals = fraction.toString().padStart(if (fractionScale == 100) 2 else 1, '0')
        "$whole$separator${decimals.trimEnd('0')}"
    }
    return VpnRate(digits, rateUnits[unit])
}
