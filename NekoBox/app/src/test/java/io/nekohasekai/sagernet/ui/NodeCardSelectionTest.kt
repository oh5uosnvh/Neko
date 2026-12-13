package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NodeCardSelectionTest {
    @Test fun switchAcknowledgementAndStopMoveTheActionLocksIndependentlyOfSelection() {
        fun check(selection: NodeCardSelection, id: Long, edit: Boolean, delete: Boolean) {
            assertEquals("edit $id in $selection", edit, selection.canEdit(id))
            assertEquals("delete $id in $selection", delete, selection.canDelete(id))
        }

        val pending = NodeCardSelection(selectedId = 2, runningId = 1)
        check(pending, 1, edit = false, delete = false)
        check(pending, 2, edit = true, delete = false)

        val switched = pending.copy(runningId = 2)
        check(switched, 1, edit = true, delete = true)
        check(switched, 2, edit = false, delete = false)

        val stopped = switched.copy(runningId = null)
        check(stopped, 2, edit = true, delete = false)
        check(stopped, 1, edit = true, delete = true)
    }
}
