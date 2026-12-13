package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupOrder
import org.junit.Assert.*
import org.junit.Test

class NodeCardOrderTest {
    @Test fun verticalCrossColumnAndDiagonalMovesUseRowMajorInsertion() {
        val ids = (1L..8L).toMutableList()
        assertTrue(NodeCardOrder.move(ids, 0, 1))
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L, 6L, 7L, 8L), ids)
        assertTrue(NodeCardOrder.move(ids, 1, 4))
        assertEquals(listOf(2L, 3L, 4L, 5L, 1L, 6L, 7L, 8L), ids)
        assertTrue(NodeCardOrder.move(ids, 4, 0))
        assertEquals((1L..8L).toList(), ids)
        for ((from, to) in listOf(0 to 0, -1 to 0, 0 to -1, 8 to 0, 0 to 8)) {
            assertFalse(NodeCardOrder.move(ids, from, to))
        }
        assertEquals((1L..8L).toList(), ids)
    }

    @Test fun aReorderSnapshotDoesNotResurrectRemovedRowsOrLoseNewRows() {
        val current = listOf(1L, 3L, 4L, 5L, 6L)
        assertEquals(listOf(4L, 3L, 1L, 5L, 6L), NodeCardOrder.reconcile(listOf(4L, 2L, 3L, 1L), current))
    }

    @Test fun explicitSortModesKeepTheirSortAndFirstCustomDragMakesAnOverride() {
        assertTrue(NodeCardOrder.canDrag(GroupOrder.ORIGIN))
        assertTrue(NodeCardOrder.canDrag(GroupOrder.CUSTOM))
        assertFalse(NodeCardOrder.canDrag(GroupOrder.BY_NAME))
        assertFalse(NodeCardOrder.canDrag(GroupOrder.BY_DELAY))
        val afterDrag = NodeCardOrder.afterDrag(GroupOrder.CUSTOM)
        assertEquals(GroupOrder.CUSTOM_MANUAL, afterDrag)
        assertTrue(NodeCardOrder.isCustom(afterDrag))
        assertTrue(NodeCardOrder.canDrag(afterDrag))
        assertEquals(afterDrag, NodeCardOrder.afterDrag(afterDrag))
        assertEquals(GroupOrder.ORIGIN, NodeCardOrder.afterDrag(GroupOrder.ORIGIN))
    }
}
