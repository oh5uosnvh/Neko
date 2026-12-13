package moe.matsuri.nb4a

// Read from a Go/JNI callback. Missing or redacted Wi-Fi metadata is not network loss.
internal inline fun optionalWifiState(read: () -> Pair<String?, String?>?): String {
    val info = try { read() } catch (_: SecurityException) { null } ?: return ""
    val ssid = info.first.orEmpty().takeUnless { it == "<unknown ssid>" }.orEmpty()
    val bssid = info.second.orEmpty().takeUnless { it == "02:00:00:00:00:00" }.orEmpty()
    return if (ssid.isEmpty() && bssid.isEmpty()) "" else "$ssid,$bssid"
}
