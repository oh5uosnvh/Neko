package io.nekohasekai.sagernet.ui

import kotlin.math.roundToInt

internal object PageTransitionTiming {
    const val KEY = "pageTransitionDurationMs"
    const val LEGACY_KEY = "pageTransitionSpeed"
    const val DEFAULT_MS = 375
    const val MIN_MS = 300
    const val MAX_MS = 1000
    const val STEP_MS = 25

    // WindowManager loads activity animations by resource ID, so use the same
    // 25 ms steps for windows and view animators rather than presenting two durations.
    fun parse(input: String): Int? = input.trim().toIntOrNull()
        ?.let { if (it == 0) MIN_MS else it.takeIf(::isSupported) }

    private fun isSupported(ms: Int) = ms in MIN_MS..MAX_MS && ms % STEP_MS == 0

    fun durationMs(saved: Int?, legacy: () -> String?): Int {
        if (saved != null && saved in 0 until MIN_MS) return MIN_MS
        if (saved != null && isSupported(saved)) return saved
        val oldSpeed = legacy()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return DEFAULT_MS
        // .57 mapped 1.0–10.0 to 255–345 ms. Round to the nearest supported duration.
        val oldMs = 245 + (oldSpeed.coerceIn(1f, 10f) * 10).roundToInt()
        return (((oldMs + STEP_MS / 2) / STEP_MS) * STEP_MS).coerceAtLeast(MIN_MS)
    }

    fun enabledDurationMs(durationMs: Int, platformEnabled: Boolean): Int =
        if (platformEnabled) durationMs else 0
}
