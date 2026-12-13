package io.nekohasekai.sagernet.bg.proto

import java.net.URI

internal object LatencySettings {
    const val DEFAULT_TIMEOUT_MS = 3500
    const val MAX_TIMEOUT_MS = 60_000
    const val DEFAULT_CONCURRENCY = 5
    const val MAX_CONCURRENCY = 64

    enum class Preset(val origin: String) {
        CLOUDFLARE("http://cp.cloudflare.com"),
        GSTATIC("http://www.gstatic.com");

        val probeUrl get() = "$origin/generate_204"
    }

    data class Address(val preset: Preset?, val custom: String) {
        val url get() = preset?.probeUrl ?: custom
    }

    // Keep the existing URL storage/backup key. Recognize exact preset probes
    // and the old Cloudflare default, preserving all other paths and origins.
    fun readAddress(stored: String?, explicitCustom: String? = null): Address {
        val url = stored.orEmpty().trim()
        val preset = matchingPreset(url)
        return when {
            url.isBlank() -> Address(Preset.CLOUDFLARE, "")
            preset != null && explicitCustom != url -> Address(preset, "")
            else -> Address(null, url)
        }
    }

    // Only ambiguous addresses need a marker. Ordinary custom URLs retain the
    // same single stored representation used by existing installs and backups.
    fun explicitCustomMarker(address: Address): String? =
        address.custom.takeIf { address.preset == null && matchingPreset(it) != null }

    private fun matchingPreset(url: String): Preset? = when (url) {
        Preset.CLOUDFLARE.origin, "${Preset.CLOUDFLARE.origin}/" -> Preset.CLOUDFLARE
        else -> Preset.entries.firstOrNull { url == it.probeUrl }
    }

    fun addressOnSave(preset: Preset?, custom: String): Address? {
        val url = custom.trim()
        if (preset != null) return Address(preset, "")
        if (url.isEmpty()) return Address(Preset.CLOUDFLARE, "")
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) ||
            uri.host.isNullOrEmpty() || uri.port > 65535) return null
        return Address(null, url)
    }

    // A single nullable group column preserves both URL and the editor's choice of preset/custom.
    // Bare URLs are always literal (including preset-looking custom URLs); null means inherit.
    private const val GROUP_PRESET_PREFIX = "preset:"

    fun writeGroupAddress(address: Address?): String? = address?.let {
        it.preset?.let { preset -> GROUP_PRESET_PREFIX + preset.name } ?: it.custom
    }

    fun readGroupAddress(stored: String?): Address? {
        val value = stored?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (value.startsWith(GROUP_PRESET_PREFIX)) {
            return Preset.entries.firstOrNull { GROUP_PRESET_PREFIX + it.name == value }
                ?.let { Address(it, "") }
        }
        return addressOnSave(null, value)
    }

    fun groupAddressOnSave(preset: Preset?, custom: String): Address? =
        if (preset == null && custom.isBlank()) null else addressOnSave(preset, custom)

    fun resolveUrl(groupOverride: String?, globalUrl: () -> String): String =
        readGroupAddress(groupOverride)?.url ?: globalUrl()

    fun timeout(stored: String?): Int = stored?.trim()?.toIntOrNull()
        ?.takeIf { it in 1..MAX_TIMEOUT_MS } ?: DEFAULT_TIMEOUT_MS

    fun concurrency(value: Int): Int = if (value <= 0) DEFAULT_CONCURRENCY else value.coerceAtMost(MAX_CONCURRENCY)
}
