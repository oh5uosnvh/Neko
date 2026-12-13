package io.nekohasekai.sagernet.backup

import java.io.File
import java.util.UUID

/** Raw subscriptions are deliberately NOT exported. Never delete them inside a DB transaction. */
internal class SnapshotQuarantine(private val original: File) {
    private val staged = File(original.parentFile, ".backup-restore-${UUID.randomUUID()}")
    private var moved = false

    fun stage() {
        if (!original.exists()) return
        check(original.renameTo(staged)) { "Cannot stage subscription cache for restore" }
        moved = true
    }

    fun rollback() {
        if (!moved) return
        // Restore has stopped the service; do not silently destroy an unexpected concurrent writer.
        check(!original.exists() && staged.renameTo(original)) { "Cannot restore subscription cache; original retained in private quarantine" }
        moved = false
    }

    fun discard() {
        if (moved) runCatching { staged.deleteRecursively() }
    }
}
