package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareTimingTest {
    private val source = BehaviorSource.HARDWARE

    // Synthetic intervals include both short and long transitions and overlapping keys.
    private fun sample(
        interval: Int, offset: Int, uniformHolds: Boolean = false, patterned: Boolean = false
    ): BehaviorSample {
        val multipliers = listOf(50, 90, 160)
        val downs = (0..8).runningFold(0L) { time, i ->
            val step = if (patterned) interval * multipliers[i % 3] / 100 else interval + (i % 3 - 1) * 25
            time + step
        }
        val ups = downs.mapIndexed { i, down -> down + if (uniformHolds) 120 else 65 + i * 5 + offset }
        return BehaviorSample(BehaviorMode.TYPING, "abcdefghij", downs, ups, emptyList())
    }

    private fun accepts(refs: List<BehaviorSample>, probe: BehaviorSample): Boolean =
        BehaviorMatcher.matches(BehaviorMatcher.score(refs, probe, source), probe, source)

    @Test fun slowEnrollmentDoesNotAuthorizeFlatDwellTimes() {
        val refs = listOf(sample(580, 0), sample(400, 1), sample(400, 2))
        assertTrue(BehaviorMatcher.consistent(refs, source))
        assertFalse(accepts(refs, sample(400, 0, uniformHolds = true)))
        assertTrue(accepts(refs, sample(400, 34)))
    }

    @Test fun matchingHoldsCannotBuyExtraToleranceWithReversedIntervals() {
        val refs = listOf(sample(580, 0), sample(400, 1), sample(400, 2))
        val probe = sample(400, 34)
        val intervals = probe.keyDownTimesMs.zipWithNext { a, b -> b - a }
        val reversed = intervals.reversed().runningFold(0L, Long::plus)
        val holds = probe.keyUpTimesMs.zip(probe.keyDownTimesMs) { up, down -> up - down }
        assertTrue(accepts(refs, probe))
        assertFalse(accepts(refs, probe.copy(keyDownTimesMs = reversed,
            keyUpTimesMs = reversed.zip(holds, Long::plus))))
    }

    private fun checkOriginalWindow(initial: List<BehaviorSample>, fourth: BehaviorSample) {
        val pending = requireNotNull(BehaviorMatcher.enrollmentStep(
            initial.take(2), initial.last(), source, true, null))
        val skipped = requireNotNull(pending.practiceSample)
        assertTrue(BehaviorMatcher.consistent(pending.samples + fourth, source))
        val result = requireNotNull(BehaviorMatcher.enrollmentStep(
            pending.samples, fourth, source, true, skipped))
        assertEquals(initial, result.samples)
        assertEquals(null, result.practiceSample)
    }

    @Test fun practiceCannotContinueDriftingOvershootOrChangeTheScoringRule() {
        val initial = listOf(sample(400, 0), sample(400, 1), sample(570, 2))
        checkOriginalWindow(initial, sample(260, 3))
        checkOriginalWindow(initial, sample(690, 3))
        checkOriginalWindow(listOf(sample(400, 0), sample(220, 1), sample(270, 2)), sample(250, 3))
    }

    @Test fun fasterPracticeStillRequiresMatchingHoldsAndBoundedTimingError() {
        // A nearly uniform rhythm has too little structure to justify a timing adjustment.
        val even = listOf(sample(150, 0), sample(190, 1), sample(230, 2))
        assertFalse(accepts(even, sample(100, 8)))
        fun patterned(interval: Int, offset: Int) = sample(interval, offset, patterned = true)
        val refs = listOf(patterned(155, 0), patterned(190, 1), patterned(225, 2))
        assertTrue(BehaviorMatcher.consistent(refs, source))
        val probe = patterned(100, 8)
        assertTrue(accepts(refs, probe))
        assertFalse(accepts(refs, patterned(100, 30)))
        assertFalse(accepts(refs, patterned(55, 8)))
        assertFalse(BehaviorMatcher.matches(BehaviorMatcher.score(refs, probe, BehaviorSource.KEYS),
            probe, BehaviorSource.KEYS))
    }
}
