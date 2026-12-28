package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeparatedRhythmTest {
    private val hardware = BehaviorSource.HARDWARE
    private val intervals = listOf(150, 390, 145, 900, 240, 1250, 165, 470, 310)
    private val holds = listOf(60, 80, 50, 80, 55, 45, 68, 42, 40, 88)

    private fun sample(
        pace: Int, dwell: Int, gaps: List<Int> = intervals, durations: List<Int> = holds
    ): BehaviorSample {
        val down = gaps.runningFold(0L) { time, gap -> time + gap * pace / 100 }
        val up = down.mapIndexed { i, time -> time + durations[i] * dwell / 100 }
        return BehaviorSample(BehaviorMode.TYPING, "abcdefghij", down, up, emptyList())
    }

    private val refs = listOf(sample(75, 99), sample(100, 100), sample(125, 101))
    private val faster = sample(56, 90)

    private fun accepts(probe: BehaviorSample, enrollment: List<BehaviorSample> = refs) =
        BehaviorMatcher.matches(BehaviorMatcher.score(enrollment, probe, hardware), probe, hardware)

    @Test fun fasterTypingKeepsBothPatternsAndShortensHolds() {
        assertTrue(BehaviorMatcher.consistent(refs, hardware))
        assertTrue(accepts(faster))
        assertTrue(accepts(faster, refs.reversed()))
        assertFalse(accepts(sample(56, 100)))
        assertFalse(accepts(sample(56, 75)))
        assertFalse(accepts(sample(56, 90, durations = holds.reversed())))
        assertFalse(accepts(sample(56, 90, gaps = intervals.reversed())))
        assertFalse(accepts(sample(49, 90)))
    }

    @Test fun timingSeparationAndStableEnrollmentAreRequired() {
        val unstable = refs.take(2) + sample(125, 115)
        assertTrue(BehaviorMatcher.consistent(unstable, hardware))
        assertFalse(accepts(faster, unstable))
        val mixed = listOf(sample(75, 99, gaps = listOf(110) + intervals.drop(1))) + refs.drop(1)
        assertTrue(BehaviorMatcher.consistent(mixed, hardware))
        assertFalse(accepts(faster, mixed))
        assertFalse(accepts(sample(56, 90, gaps = listOf(95) + intervals.drop(1))))
        assertFalse(accepts(sample(56, 90, durations = holds.map { 45 + it / 4 })))
        // A failed practice check must leave ordinary typing available.
        assertTrue(accepts(sample(98, 100), unstable))
    }

    @Test fun similarPatternsAloneCannotOverrideInsufficientTimeBetweenKeys() {
        val longerHolds = listOf(sample(75, 114), sample(100, 115), sample(125, 116))
        assertTrue(BehaviorMatcher.consistent(longerHolds, hardware))
        // Both probes have the same holds. Only the first retains a threefold
        // geometric mean ratio of press intervals to the corresponding holds.
        assertTrue(accepts(sample(56, 108), longerHolds))
        assertFalse(accepts(sample(51, 108), longerHolds))
        assertTrue(accepts(sample(51, 90)))
    }

    @Test fun aLocalDwellDifferenceNeedsReliableShapeAndAllAbsoluteChecks() {
        val varied = holds.toMutableList().apply { this[7] = 75 }
        val probe = sample(56, 90, durations = varied)
        assertTrue(accepts(probe))
        assertTrue(accepts(probe, refs.reversed()))
        assertFalse(accepts(sample(56, 90, durations = varied.toMutableList().apply { this[7] = 90 })))
        assertFalse(accepts(sample(56, 90, gaps = intervals.reversed(), durations = varied)))
        assertFalse(accepts(sample(49, 90, durations = varied)))
        assertFalse(accepts(sample(56, 90, gaps = listOf(95) + intervals.drop(1), durations = varied)))
        val bound = BehaviorMatcher.score(refs, probe, hardware, modelBound = true)
        assertFalse(BehaviorMatcher.matches(bound, probe, hardware))
        assertFalse(BehaviorModelRegistry().verify(null, BehaviorSource.KEYS, refs, probe))
    }

    @Test fun compensationIsLimitedToUnboundStandaloneHardware() {
        val registry = BehaviorModelRegistry()
        var calls = 0
        registry.install(BehaviorChannel.HARDWARE_KEYS, "ab".repeat(32), 0.5f) {
            calls++
            1f
        }
        val policy = requireNotNull(registry.policy(hardware, refs.first()))
        assertTrue(registry.verify(null, hardware, refs, faster))
        assertFalse(registry.verify(policy, hardware, refs, faster))
        assertEquals(0, calls)
        assertTrue(registry.verify(policy, hardware, refs, sample(98, 100)))
        assertEquals(1, calls)
        assertFalse(registry.verify(null, BehaviorSource.KEYS, refs, faster))
        assertFalse(accepts(faster.copy(phrase = "abcdefghik")))
    }
}
