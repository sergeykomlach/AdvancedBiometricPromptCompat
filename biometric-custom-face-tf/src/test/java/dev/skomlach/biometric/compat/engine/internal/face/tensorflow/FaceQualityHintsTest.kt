package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceQualityHintsTest {
    @Test
    fun shortBlurAndAlternatingHintsDoNotInterruptTheUser() {
        val hints = FaceQualityHints()
        assertFalse(hints.shouldShow(1, 0))
        assertFalse(hints.shouldShow(2, 120))
        assertFalse(hints.shouldShow(1, 220))
        assertFalse(hints.shouldShow(1, 340))
        assertTrue(hints.shouldShow(1, 570))
        assertFalse(hints.shouldShow(1, 900))
        assertTrue(hints.shouldShow(1, 3000))
        assertFalse(hints.shouldShow(2, 3050))
        assertFalse(hints.shouldShow(2, 3400))
        assertTrue(hints.shouldShow(2, 4100))
    }

    @Test
    fun validFrameOrNewSessionCannotInheritAnOldBlurStreak() {
        val hints = FaceQualityHints()
        assertFalse(hints.shouldShow(3, 25))
        hints.interrupt()
        assertFalse(hints.shouldShow(3, 610))
        assertTrue(hints.shouldShow(3, 940))
        hints.interrupt()
        assertFalse(hints.shouldShow(3, 980))
        assertFalse(hints.shouldShow(3, 1400))
        hints.clear()
        assertFalse(hints.shouldShow(3, 1500))
        assertTrue(hints.shouldShow(3, 1800))
    }

    @Test
    fun alternatingIssuesStillGiveActionableGuidance() {
        val hints = FaceQualityHints()
        for (i in 0..9) assertFalse(hints.shouldShow(i % 2 + 1, i * 100L))
        assertTrue(hints.shouldShow(1, 1000))
        assertFalse(hints.shouldShow(2, 1100))
    }
}
