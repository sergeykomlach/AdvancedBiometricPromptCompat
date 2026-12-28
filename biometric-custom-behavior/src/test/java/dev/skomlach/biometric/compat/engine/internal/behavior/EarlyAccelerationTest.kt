package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test

class EarlyAccelerationTest {
    private val initial = listOf(sample(0, 510), sample(1, 275), sample(2, 300))
    private val steady = listOf(sample(3, 215), sample(4, 230), sample(5, 205))

    // Vary the key pattern independently of the time between presses.
    private fun sample(index: Int, gap: Int, meanHold: Int = 90): BehaviorSample {
        val source = ExtendedEnrollmentTest.attempt(index)
        val holds = source.keyUpTimesMs.zip(source.keyDownTimesMs) { up, down -> up - down }
        val offset = meanHold - holds.average().toLong()
        val down = List(9) { gap + if (it % 2 == 0) -20 else 20 }
            .runningFold(0L) { time, interval -> time + interval }
        return source.copy(keyDownTimesMs = down, keyUpTimesMs = down.mapIndexed { i, t -> t + holds[i] + offset })
    }

    private fun enroll(
        attempts: List<BehaviorSample>, policy: EnrollmentPolicy = EnrollmentPolicy.EXTENDED,
        models: BehaviorModelRegistry = BehaviorModelRegistry()
    ) = attempts.fold(BehaviorMatcher.EnrollmentStep(emptyList())) { step, next ->
        requireNotNull(models.advanceEnrollment(step, next, BehaviorSource.HARDWARE, policy))
    }

    @Test fun rapidStartUsesPracticeOnlyForExplicitUnboundEnrollment() {
        assertEquals(initial, enroll(initial, EnrollmentPolicy.STANDARD).samples)
        assertEquals(initial, enroll(initial, EnrollmentPolicy.ADAPTIVE).samples)
        val models = BehaviorModelRegistry()
        models.install(BehaviorChannel.HARDWARE_KEYS, "34".repeat(32), 0.5f) { 0f }
        assertEquals(initial, enroll(initial, models = models).samples)
        assertEquals(3, enroll(initial).additionalSamplesRequired)
        val pending = enroll(initial + steady.take(2))
        assertEquals(1, pending.additionalSamplesRequired)
        assertNull(pending.advance(initial.first(), BehaviorSource.HARDWARE, EnrollmentPolicy.EXTENDED))
        val result = enroll(initial + steady)
        assertEquals(initial.take(2) + steady.last(), result.samples)
        assertTrue(result.extendedSelection)
        assertEquals(0, result.additionalSamplesRequired)
    }

    @Test fun variablePracticeCanReplaceTheEntireTriple() {
        val practice = listOf(steady.first(), sample(4, 365), sample(5, 225))
        val result = enroll(initial + practice)
        assertEquals(practice, result.samples)
        assertTrue(result.extendedSelection)
    }

    @Test fun oneFastAttemptOrUnstableHoldsDoNotTriggerLongerPractice() {
        val shortLived = listOf(initial.first(), sample(1, 480), initial.last())
        val changingHolds = initial.take(2) + sample(2, 300, 120)
        for (attempts in listOf(shortLived, changingHolds)) {
            assertEquals(attempts, enroll(attempts).samples)
        }
    }

    @Test fun lossOfStableHoldsOrReturnToSlowTypingStopsPracticeImmediately() {
        for (fourth in listOf(sample(3, 215, 120), sample(3, 450))) {
            val result = enroll(initial + fourth)
            assertEquals(initial, result.samples)
            assertFalse(result.extendedSelection)
            assertEquals(0, result.additionalSamplesRequired)
        }
    }

    @Test fun earlyExitStillHonorsTheOrdinaryFourthAttempt() {
        val slower = listOf(initial.first(), sample(1, 230), sample(2, 365))
        val fourth = sample(3, 300, 120)
        assertEquals(3, enroll(slower).additionalSamplesRequired)
        val expected = slower.drop(1) + fourth
        assertEquals(expected, enroll(slower + fourth, EnrollmentPolicy.ADAPTIVE).samples)
        val result = enroll(slower + fourth)
        assertEquals(expected, result.samples)
        assertFalse(result.extendedSelection)
    }

    @Test fun inconsistentPracticeCannotUseAnOtherwiseValidLastSample() {
        val first = steady.first()
        val down = first.keyDownTimesMs
        val inverted = first.copy(keyUpTimesMs = down.mapIndexed { i, t -> t + 180 - (first.keyUpTimesMs[i] - t) })
        val result = enroll(initial + inverted + steady.drop(1))
        assertEquals(initial, result.samples)
        assertFalse(result.extendedSelection)
    }

    @Test fun fasterAnchorsAtTheSameCalibrationCeilingDoNotReplaceReferences() {
        val attempts = listOf(510, 275, 300, 215, 230, 205).mapIndexed { i, gap -> sample(i, gap, 55) }
        val original = attempts.take(3)
        val anchors = original.take(2) + attempts.last()
        assertEquals(1.15, BehaviorMatcher.calibration(original).scale, 0.0)
        assertEquals(1.15, BehaviorMatcher.calibration(anchors).scale, 0.0)
        val result = enroll(attempts)
        assertEquals(original, result.samples)
        assertFalse(result.extendedSelection)
    }

    @Test fun slowerAnchorsDoNotReplaceReferences() {
        val unchanged = listOf(sample(3, 320), sample(4, 325), sample(5, 335))
        val result = enroll(initial + unchanged)
        assertEquals(initial, result.samples)
        assertFalse(result.extendedSelection)
    }
}
