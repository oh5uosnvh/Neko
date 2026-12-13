package io.nekohasekai.sagernet.widget

import org.junit.Assert.*
import org.junit.Test

class GroupTabUpdateMotionTest {
    @Test fun ringOnlyOccupiesAFullyExtendedCapsuleInEitherDirection() {
        val motion = GroupTabUpdateMotion
        assertEquals(0f, motion.extension(0f), 0f)
        assertEquals(0f, motion.ring(.52f), 0f)
        assertEquals(1f, motion.extension(.52f), 0f)
        assertEquals(1f, motion.ring(1f), 0f)
        for (frame in 0..100) {
            val progress = frame / 100f
            if (motion.ring(progress) > 0f) assertEquals(1f, motion.extension(progress), 0f)
            if (motion.extension(progress) < 1f) assertEquals(0f, motion.ring(progress), 0f)
        }
    }

    @Test fun anInterruptedUpdateOnlyAnimatesRemainingDistance() {
        val motion = GroupTabUpdateMotion
        assertTrue(motion.duration(.75f, true) < motion.duration(0f, true))
        assertTrue(motion.duration(.25f, false) < motion.duration(1f, false))
        assertEquals(1f, motion.target(true), 0f)
        assertEquals(0f, motion.target(false), 0f)
    }
}
