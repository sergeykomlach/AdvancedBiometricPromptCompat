package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test

class SequentialTypingTest {
    private val profile = ContinuousTypingProfile(sequential = true)

    private fun block(index: Int, slow: Boolean = false): ContinuousTypingSignal? {
        val down = LongArray(50) { i -> (if (slow) 480L else 155L) * i + (index + 7 * i) % 29 }
        val up = LongArray(50) { i -> down[i] + (if (slow) 310L else 72L) + (13 * i + index) % 23 }
        return profile.add(down, up)
    }

    private fun enroll() {
        repeat(5) { assertNull(block(it)) }
        assertEquals(ContinuousTypingSignal.BASELINE_READY, block(5))
    }

    @Test fun threeHundredPressesEnrollAndNoPartialProbeCanConfirm() {
        enroll()
        repeat(5) { assertNull(block(6 + it)) }
        assertEquals(ContinuousTypingSignal.CONSISTENT, block(11))
        assertNull(block(12))
    }

    @Test fun earlyMismatchCannotBeReversedOrBecomeTheNextReference() {
        enroll()
        val mismatch = (6..11).map { block(it, slow = true) }
        assertTrue(mismatch.dropLast(1).contains(ContinuousTypingSignal.RECHECK))
        assertEquals(listOf(ContinuousTypingSignal.RECHECK), mismatch.filterNotNull())
        repeat(5) { assertNull(block(12 + it)) }
        assertEquals(ContinuousTypingSignal.CONSISTENT, block(17))
    }

    @Test fun aRejectedPrefixCannotRestartVerificationInsideTheSameProbe() {
        enroll()
        val first = (6..11).map { block(it, slow = it < 10) }
        assertTrue(first.take(4).contains(ContinuousTypingSignal.RECHECK))
        assertEquals(1, first.count { it != null })
        val second = (12..17).map { block(it) }
        assertTrue(second.take(5).all { it == null })
        assertEquals(ContinuousTypingSignal.CONSISTENT, second.last())
    }

    @Test fun matchingHistogramsCannotOverrideTheOriginalDistanceVeto() {
        val signals = (0 until 12).map { window ->
            val down = LongArray(50) { i -> 160L * i + (11 * window + 17 * i) % 61 }
            val shift = if (window < 6) 0 else 8
            val up = LongArray(50) { i -> down[i] + 50L + (13 * i + window) % 79 + shift }
            profile.add(down, up)
        }
        assertEquals(listOf(ContinuousTypingSignal.BASELINE_READY, ContinuousTypingSignal.RECHECK),
            signals.filterNotNull())
        assertEquals(ContinuousTypingSignal.RECHECK, signals.last())
    }

    @Test fun duplicateAndMalformedInputCannotContributeEvidence() {
        enroll()
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, block(2))
        profile.clear()
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, profile.add(LongArray(49), LongArray(49)))
        enroll()
        assertNull(block(6))
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, block(6))
    }

    @Test fun clearingDuringVerificationDiscardsEvidenceAndFingerprints() {
        enroll()
        repeat(4) { block(it + 6, slow = true) }
        profile.clear()
        enroll()
        assertNull(block(6, slow = true))
    }
}
