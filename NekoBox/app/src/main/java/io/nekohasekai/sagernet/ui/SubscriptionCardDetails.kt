package io.nekohasekai.sagernet.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class SubscriptionCardDetails(val used: Long, val total: Long?, val expiry: String?) {
    companion object {
        private val units = listOf("kb", "MB", "GB", "TB", "PB")
        private val expiryFormat = DateTimeFormatter.ofPattern("uuuu-M-d", Locale.ROOT)
        private val updateFormat = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT)

        fun from(
            userInfo: String?, bytesUsed: Long?, bytesRemaining: Long?, expiryDate: Int?,
            zone: ZoneId = ZoneId.systemDefault(),
        ): SubscriptionCardDetails {
            val fields = mutableMapOf<String, Long>()
            userInfo.orEmpty().split(';').forEach { field ->
                val key = field.substringBefore('=').trim().lowercase(Locale.ROOT)
                val value = field.substringAfter('=', "").trim().toLongOrNull()
                if (value != null && value >= 0 && key !in fields) fields[key] = value
            }
            val reportedUsed = bytesUsed?.coerceAtLeast(0) ?: 0
            val remaining = bytesRemaining?.coerceAtLeast(0)
            val structured = reportedUsed > 0 || (remaining ?: 0) > 0
            val used = if (structured) reportedUsed
                else sum(fields["upload"] ?: 0, fields["download"] ?: 0)
            val total = if (structured) remaining?.let { sum(used, it) }
                else fields["total"]
            val expiry = formatDate(fields["expire"], zone, expiryFormat)
                ?: formatDate(expiryDate?.toLong(), zone, expiryFormat)
            return SubscriptionCardDetails(used, total?.takeIf { it > 0 }, expiry)
        }

        private fun sum(first: Long, second: Long) = first + second.coerceAtMost(Long.MAX_VALUE - first)

        fun compactBytes(bytes: Long, spaced: Boolean = false): String {
            var amount = bytes.toDouble() / 1024
            var unit = 0
            while (amount >= 1024 && unit < units.lastIndex) {
                amount /= 1024
                unit++
            }
            val number = if (amount >= 100 || amount == amount.toLong().toDouble()) amount.toLong().toString()
                else String.format(Locale.ROOT, "%.2f", amount).trimEnd('0').trimEnd('.')
            return number + (if (spaced) " " else "") + units[unit]
        }

        fun updated(seconds: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
            formatDate(seconds, zone, updateFormat) ?: "-"

        private fun formatDate(seconds: Long?, zone: ZoneId, format: DateTimeFormatter): String? =
            seconds?.takeIf { it in 1..253402300799L }?.let { format.format(Instant.ofEpochSecond(it).atZone(zone)) }
    }
}
