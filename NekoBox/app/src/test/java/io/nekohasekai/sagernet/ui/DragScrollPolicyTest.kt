package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class DragScrollPolicyTest {
    @Test fun edgeDistanceDoesNotAccelerateDragging() {
        for (factor in listOf(.1f, .5f, 1f)) {
            val step = DragScrollPolicy.pixels(20, 1, factor)
            assertTrue(step > 0)
            assertEquals(step, DragScrollPolicy.pixels(20, 10000, factor))
            assertEquals(-step, DragScrollPolicy.pixels(20, -10000, factor))
            assertEquals(0, DragScrollPolicy.pixels(20, 0, factor))
        }
    }
    @Test fun decimalSettingsAreValidatedAndFinite() {
        assertEquals(5.5f, DragScrollPolicy.parse("5,5")!!, 0f)
        for (value in listOf("NaN", "Infinity", "0", "11", "")) assertNull(DragScrollPolicy.parse(value))
        assertEquals(2.5f, DragScrollPolicy.normalize(Float.NaN), 0f)
        assertEquals(1f, DragScrollPolicy.normalize(-1f), 0f)
        assertEquals(10f, DragScrollPolicy.normalize(20f), 0f)
    }
}
