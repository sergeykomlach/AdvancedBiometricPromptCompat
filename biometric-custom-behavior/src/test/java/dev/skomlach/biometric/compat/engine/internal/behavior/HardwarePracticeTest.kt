package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwarePracticeTest {
    private val hardware = BehaviorSource.HARDWARE
    private val holds = listOf(70, 120, 80, 130, 75, 120, 90, 130, 90, 75)
    private val practiced = listOf(174, 240, 331, 240, 240, 240, 240, 240, 240)

    private fun typing(intervals: List<Int>, durations: List<Int>): BehaviorSample {
        val down = intervals.runningFold(0L) { t, gap -> t + gap }
        return BehaviorSample(BehaviorMode.TYPING, "abcdefghij", down, down.zip(durations) { t, hold ->
            t + hold
        }, emptyList())
    }

    // Pauses move between positions during enrollment. The pattern of key holds persists.
    private val variable = listOf(
        typing(listOf(280, 480, 820, 280, 480, 820, 280, 480, 820), holds),
        typing(listOf(280, 820, 480, 820, 280, 480, 480, 820, 280), holds.map { it + 1 }),
        typing(listOf(480, 280, 820, 480, 820, 280, 820, 280, 480), holds.map { it - 1 })
    )

    private fun accepts(
        refs: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource = hardware
    ) = BehaviorMatcher.matches(BehaviorMatcher.score(refs, probe, source), probe, source)

    @Test fun fasterAndSmootherRhythmStillRequiresTheEnrolledHoldPattern() {
        val probe = typing(practiced, holds)
        assertTrue(BehaviorMatcher.consistent(variable, hardware))
        assertTrue(accepts(variable, probe))
        assertTrue(accepts(variable.reversed(), probe))
        assertFalse(accepts(variable, typing(practiced, holds.reversed())))
        assertFalse(accepts(variable, typing(practiced, List(10) { 98 })))
        assertFalse(accepts(variable, typing(practiced, holds.map { it + 17 })))
        assertFalse(accepts(variable, typing(List(9) { 240 }, holds)))
        assertFalse(accepts(variable, typing(practiced.reversed(), holds)))
        assertFalse(accepts(variable, typing(practiced.map { it / 3 }, holds)))
        assertFalse(accepts(variable, typing(listOf(140, 240, 410, 140, 240, 410, 140, 240, 410), holds)))
    }

    @Test fun inconsistentPauseDispersionDoesNotBuyExtraTempoTolerance() {
        // Same median interval at every position, but a less consistent third enrollment.
        val wider = typing(listOf(480, 210, 1100, 480, 1100, 210, 1100, 210, 480), holds)
        val refs = variable.take(2) + wider
        assertTrue(BehaviorMatcher.consistent(refs, hardware))
        val probe = typing(practiced, holds)
        assertTrue(accepts(variable, probe))
        assertFalse(accepts(refs, probe))
    }

    @Test fun compensationDoesNotTransferToOtherInputs() {
        val probe = typing(practiced, holds)
        val legacy = BehaviorMatcher.typingScore(variable, probe, external = false)
        for (source in listOf(BehaviorSource.KEYS, BehaviorSource.RAW)) {
            assertEquals(legacy, BehaviorMatcher.score(variable, probe, source).total, 0f)
        }
        val four = variable + typing(practiced.map { it * 2 }, holds)
        assertEquals(BehaviorMatcher.typingScore(four, probe, false),
            BehaviorMatcher.score(four, probe, hardware).total, 0f)
        assertFalse(accepts(variable, probe.copy(phrase = "abcdefghik")))
    }

    @Test fun installedModelCannotApproveAnAccelerationOutsideItsCalibration() {
        val probe = typing(practiced, holds)
        val registry = BehaviorModelRegistry()
        var calls = 0
        var decision = 1f
        registry.install(BehaviorChannel.HARDWARE_KEYS, "ab".repeat(32), 0.5f) {
            calls++
            decision
        }
        val policy = requireNotNull(registry.policy(hardware, variable.first()))
        assertTrue(registry.verify(null, hardware, variable, probe))
        assertFalse(registry.verify(policy, hardware, variable, probe))
        assertEquals(0, calls)
        val ordinary = typing(listOf(280, 480, 820, 480, 480, 480, 480, 480, 480), holds)
        assertTrue(registry.verify(policy, hardware, variable, ordinary))
        decision = 0f
        assertFalse(registry.verify(policy, hardware, variable, ordinary))
        assertEquals(2, calls)
    }

    @Test fun compactHoldsCanSupportPracticeOnAStructuredSlowerCadence() {
        fun sample(interval: Int, offset: Int) = typing(
            List(9) { listOf(interval / 2, interval, interval * 2)[it % 3] },
            List(10) { 80 + 2 * it + offset }
        )
        val refs = listOf(sample(192, -1), sample(240, 0), sample(300, 1))
        val probe = sample(120, 8)
        assertTrue(BehaviorMatcher.consistent(refs, hardware))
        assertTrue(accepts(refs, probe))
        assertFalse(accepts(refs, sample(120, 25)))
        val flat = probe.copy(keyUpTimesMs = probe.keyDownTimesMs.map { it + 97L })
        assertFalse(accepts(refs, flat))
        assertFalse(accepts(refs, sample(70, 8)))
        assertFalse(accepts(refs, probe, BehaviorSource.KEYS))
        val registry = BehaviorModelRegistry()
        registry.install(BehaviorChannel.HARDWARE_KEYS, "cd".repeat(32), 0.5f) { 1f }
        val policy = requireNotNull(registry.policy(hardware, refs.first()))
        assertFalse(registry.verify(policy, hardware, refs, probe))
    }
}
