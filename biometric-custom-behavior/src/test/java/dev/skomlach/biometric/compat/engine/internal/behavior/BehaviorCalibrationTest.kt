package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BehaviorCalibrationTest {
    private fun accepts(refs: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource): Boolean =
        BehaviorMatcher.matches(BehaviorMatcher.score(refs, probe, source), probe, source)

    private fun typing(delta: Long, tempo: Int = 100, irregular: Boolean = false, length: Int = 10): BehaviorSample {
        val downs = (1 until length).runningFold(0L) { t, i ->
            val scale = if (!irregular) tempo else if (i % 2 == 0) 200 else 30
            t + (210L + i * 13) * scale / 100
        }
        return BehaviorSample(BehaviorMode.TYPING, "abcdefghij".take(length), downs,
            downs.mapIndexed { i, t -> t + 61 + 4 * i + delta }, emptyList())
    }

    private val variable = listOf(typing(0, 160), typing(1), typing(2))

    @Test fun onlyUnsettledHardwareEnrollmentCanRequestOneMoreSample() {
        val slowing = listOf(typing(0), typing(1), typing(2, 160))
        val hardware = BehaviorSource.HARDWARE
        fun enroll(samples: List<BehaviorSample>, source: BehaviorSource = hardware, adaptive: Boolean = true) =
            requireNotNull(BehaviorMatcher.enrollmentStep(samples.take(2), samples.last(), source, adaptive, null))
        assertEquals(slowing, enroll(slowing, adaptive = false).samples)
        assertEquals(slowing, enroll(slowing, BehaviorSource.KEYS).samples)
        assertEquals(slowing, enroll(slowing, BehaviorSource.RAW).samples)
        assertEquals(variable, enroll(variable).samples) // Already settled after a slow start.
        val pending = enroll(slowing)
        assertEquals(slowing.drop(1), pending.samples)
        val skipped = requireNotNull(pending.practiceSample)
        fun finish(next: BehaviorSample, source: BehaviorSource = hardware) =
            BehaviorMatcher.enrollmentStep(pending.samples, next, source, true, skipped)
        assertEquals(null, finish(typing(0)))
        assertEquals(null, finish(typing(1)))
        assertEquals(null, finish(typing(3), BehaviorSource.KEYS))
        val fourth = typing(3)
        val done = requireNotNull(finish(fourth))
        assertEquals(slowing.drop(1) + fourth, done.samples)
        assertEquals(null, done.practiceSample)
        assertTrue(BehaviorMatcher.consistent(done.samples, hardware))
    }

    @Test fun practiceCannotReplaceAnEnrollmentWithALooserTimingBudget() {
        val source = BehaviorSource.HARDWARE
        val initial = listOf(typing(0, 60), typing(1, 60), typing(2, 120))
        val pending = requireNotNull(BehaviorMatcher.enrollmentStep(
            initial.take(2), initial.last(), source, true, null))
        val first = requireNotNull(pending.practiceSample)
        val fourth = typing(3, 120)
        assertTrue(BehaviorMatcher.consistent(pending.samples + fourth, source))
        val done = requireNotNull(BehaviorMatcher.enrollmentStep(pending.samples, fourth, source, true, first))
        assertEquals(initial, done.samples)
        assertEquals(null, done.practiceSample)
    }

    @Test fun personalTimingBudgetUsesEnrollmentOnlyAndPreservesOtherSources() {
        val slow = listOf(typing(0, 250), typing(1, 160), typing(2, 160))
        val probe = typing(32, 157)
        val hardware = BehaviorSource.HARDWARE
        assertTrue(BehaviorMatcher.consistent(slow, hardware))
        assertTrue(accepts(slow, probe, hardware))
        assertTrue(accepts(slow.reversed(), probe, hardware))
        assertFalse(accepts(slow, typing(41, 157), hardware))
        assertFalse(accepts(slow, typing(4, 56), hardware))
        val fast = listOf(typing(0, 120), typing(1, 53), typing(2, 53))
        assertFalse(accepts(fast, typing(26, 53), hardware))
        assertEquals(BehaviorMatcher.typingScore(slow, probe, false),
            BehaviorMatcher.score(slow, probe, BehaviorSource.KEYS).total, 0f)
    }

    @Test fun repeatedHardwarePhraseAllowsBoundedPracticeSpeedupOnly() {
        val refs = variable
        val practiced = typing(4, tempo = 60)
        val source = BehaviorSource.HARDWARE
        assertTrue(BehaviorMatcher.consistent(refs, source))
        assertTrue(accepts(refs, practiced, source))
        assertTrue(accepts(refs.reversed(), practiced, source))
        assertFalse(accepts(refs, practiced, BehaviorSource.KEYS))
        assertFalse(accepts(refs, practiced, BehaviorSource.RAW))
        assertFalse(accepts(refs, practiced.copy(phrase = "abcdefghik"), source))
        assertFalse(accepts(refs, typing(4, irregular = true), source))
        assertFalse(accepts(refs, typing(4, tempo = 25), source))
        assertFalse(accepts(refs, typing(4, tempo = 200), source))
        assertFalse(accepts(refs, typing(50, tempo = 58), source))
        assertFalse(accepts(refs.take(2), practiced, source))
        assertFalse(accepts((0L..2L).map { typing(it, length = 9) }, typing(4, 58, length = 9), source))
    }

    @Test fun stableEnrollmentOrOneUnstableIntervalKeepsTheOriginalRhythm() {
        val refs = (0L..2L).map { typing(it) }
        val probe = typing(4, tempo = 60)
        val last = refs.last()
        val slowerEnd = last.copy(
            keyDownTimesMs = last.keyDownTimesMs.dropLast(1) + (last.keyDownTimesMs.last() + 250),
            keyUpTimesMs = last.keyUpTimesMs.dropLast(1) + (last.keyUpTimesMs.last() + 250))
        for (batch in listOf(refs, refs.take(2) + slowerEnd, variable + typing(3))) {
            val legacy = BehaviorMatcher.typingScore(batch, probe, false)
            assertEquals(legacy, BehaviorMatcher.score(batch, probe, BehaviorSource.HARDWARE).total, 0f)
        }
        assertFalse(accepts(refs, probe, BehaviorSource.HARDWARE))
        assertTrue(accepts(refs, typing(4), BehaviorSource.HARDWARE))
    }

    @Test fun calibrationRequiresAnAbsoluteTimingChangeAcrossMostEnrolledIntervals() {
        val first = typing(0)
        fun shifted(count: Int, gap: Long): BehaviorSample {
            fun move(times: List<Long>) = times.mapIndexed { i, t -> t + gap * minOf(i, count) }
            return first.copy(keyDownTimesMs = move(first.keyDownTimesMs), keyUpTimesMs = move(first.keyUpTimesMs))
        }
        fun matches(count: Int, gap: Long): Boolean {
            val refs = listOf(shifted(count, gap), typing(1), typing(2))
            return accepts(refs, typing(4, 60), BehaviorSource.HARDWARE)
        }
        assertFalse(matches(4, 125))
        assertFalse(matches(9, 124))
        assertTrue(matches(5, 125))
    }

    private fun signature(height: Int, shift: Int = 0) = BehaviorSample(
        BehaviorMode.SIGNATURE, null, emptyList(), emptyList(),
        (0..96).map { i ->
            BehaviorPoint((2.5 * i + shift * sin(i * PI / 16)).toFloat(),
                (height * sin(i * PI / 24)).toFloat(), i * 10L + if (i >= 48) 160 else 0,
                0.45f + i % 5 * 0.002f, 0.10f + i % 7 * 0.001f, if (i >= 48) 1 else 0)
        })

    @Test fun stylusVariationRequiresTwoWholeReferencesWithConsistentContactAndTiming() {
        val refs = listOf(36, 38, 40).map { signature(it) }
        val probe = signature(48, 28)
        val source = BehaviorSource.STYLUS
        assertTrue(BehaviorMatcher.consistent(refs, source))
        assertTrue(accepts(refs, probe, source))
        assertTrue(accepts(refs.reversed(), probe, source))
        assertFalse(accepts(refs, probe, BehaviorSource.FINGER))
        assertFalse(accepts(refs, probe, BehaviorSource.RAW))
        fun altered(change: (BehaviorPoint) -> BehaviorPoint) =
            probe.copy(strokePoints = probe.strokePoints.map(change))
        assertFalse(accepts(refs, altered { it.copy(pressure = null) }, source))
        assertFalse(accepts(refs, altered { it.copy(pressure = 0.45f) }, source))
        assertFalse(accepts(refs, altered { it.copy(pressure = it.pressure!! + 0.16f) }, source))
        assertFalse(accepts(refs, altered { it.copy(timestampMs = it.timestampMs * 5 / 4) }, source))
        assertFalse(accepts(refs, altered { it.copy(strokeId = if (it.timestampMs > 900) 2 else it.strokeId) }, source))
        val mixed = listOf(refs[0], refs[1].copy(strokePoints = refs[1].strokePoints.map {
            it.copy(pressure = it.pressure!! + 0.16f)
        }), refs[2].copy(strokePoints = refs[2].strokePoints.map { it.copy(timestampMs = it.timestampMs * 5 / 4) }))
        assertFalse(accepts(mixed, probe, source))
    }

    @Test fun localStrokeEvidenceIsSpecificToTheStylusAndCannotBridgePenLifts() {
        val refs = listOf(36, 38, 40).map { signature(it) }
        val probe = signature(48, 32)
        val source = BehaviorSource.STYLUS
        assertTrue(accepts(refs, probe, source))
        assertFalse(accepts(refs, probe, BehaviorSource.FINGER))
        assertFalse(accepts(refs, probe, BehaviorSource.RAW))
        fun changed(block: (BehaviorPoint) -> BehaviorPoint) = probe.copy(strokePoints = probe.strokePoints.map(block))
        assertTrue(accepts(refs, changed { it.copy(timestampMs = it.timestampMs + 8_000_000_000L) }, source))
        assertFalse(accepts(refs, changed { it.copy(pressure = null) }, source))
        assertFalse(accepts(refs, changed { it.copy(timestampMs = it.timestampMs * 2) }, source))
        assertFalse(accepts(refs, changed { it.copy(strokeId = 1) }, source))
        assertFalse(accepts(refs, changed { it.copy(pressure = if (it.strokeId == 0) 0.1f else 0.8f) }, source))
    }

    @Test fun individualCalibrationDoesNotChangeCombinedOrBypassTheVeto() {
        val refs = variable
        val probe = typing(4, 60)
        val registry = BehaviorModelRegistry()
        var calls = 0
        registry.install(BehaviorChannel.HARDWARE_KEYS, "ab".repeat(32), 0.5f) { calls++; 0f }
        val source = BehaviorSource.HARDWARE
        val policy = requireNotNull(registry.policy(source, refs.first()))
        assertFalse(registry.verify(policy, source, refs, probe))
        assertEquals(1, calls)
        fun combined(keys: BehaviorSample, height: Int) = keys.copy(
            mode = BehaviorMode.COMBINED, strokePoints = signature(height).strokePoints)
        assertFalse(accepts(refs.mapIndexed { i, keys -> combined(keys, 38 + i) },
            combined(probe, 39), BehaviorSource.HARDWARE_STYLUS))
    }
}
