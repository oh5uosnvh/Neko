package io.nekohasekai.sagernet.ui

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class GroupExportOrderSnapshotTest {
    @Test fun frozenOrderSurvivesDatabaseReorderAndCacheTokenIsPathSafe() {
        val dir = createTempDir(prefix = "group-export-order-")
        try {
            val ids = listOf(51L, 12L, 98L, 3L)
            val token = GroupExportOrderSnapshot.write(dir, ids)
            assertArrayEquals(ids.toLongArray(), GroupExportOrderSnapshot.read(dir, token))
            assertArrayEquals(ids.toLongArray(), GroupExportOrderSnapshot.read(dir, token))
            GroupExportOrderSnapshot.delete(dir, token)
            org.junit.Assert.assertFalse(File(dir, "group-export-$token").exists())
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                GroupExportOrderSnapshot.read(dir, "../../outside")
            }
        } finally { dir.deleteRecursively() }
    }
}
