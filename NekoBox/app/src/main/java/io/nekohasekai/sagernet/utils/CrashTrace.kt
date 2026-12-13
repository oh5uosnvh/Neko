package io.nekohasekai.sagernet.utils

internal object CrashTrace {
    /** Exception messages can carry subscription links or raw user configuration. */
    fun format(error: Throwable): String = buildString {
        val seen = java.util.IdentityHashMap<Throwable, Unit>()
        var current: Throwable? = error
        repeat(8) { depth ->
            val cause = current ?: return@buildString
            if (seen.put(cause, Unit) != null) return@buildString
            if (depth > 0) append("Caused by: ")
            appendLine(cause.javaClass.name)
            val frames = cause.stackTrace
            for (index in 0 until minOf(frames.size, 96)) append("    at ").appendLine(frames[index])
            if (frames.size > 96) appendLine("    … ${frames.size - 96} more frames")
            current = cause.cause
        }
        if (current != null) appendLine("    … remaining causes omitted")
    }
}
