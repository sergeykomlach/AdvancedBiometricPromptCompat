package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test

class ExtendedEnrollmentTest {
    private val hardware = BehaviorSource.HARDWARE

    internal companion object {
        fun attempt(index: Int, percent: Int = 100): BehaviorSample {
            val durations = when (index) {
                0 -> listOf(90, 50, 70, 85, 60, 55, 75, 85, 50, 65)
                1 -> listOf(80, 55, 60, 80, 60, 85, 50, 90, 55, 60)
                2 -> listOf(60, 55, 70, 90, 60, 45, 55, 75, 60, 85)
                else -> listOf(85, 55, 70, 85, 65, 60, 55, 90, 60, 70)
            }
            val down = List(9) { if (it % 2 == 0) 700 else 380 }
                .runningFold(0L) { time, gap -> time + gap * percent / 100 }
            return BehaviorSample(BehaviorMode.TYPING, "abcdefghij", down,
                down.mapIndexed { i, t -> t + durations[i] + index }, emptyList())
        }

        val original = listOf(attempt(0, 125), attempt(1, 100), attempt(2, 90))
        val practice = listOf(attempt(3, 95), attempt(4, 75), attempt(5, 70))
    }

    private fun enroll(attempts: List<BehaviorSample>, policy: EnrollmentPolicy = EnrollmentPolicy.EXTENDED,
                       source: BehaviorSource = hardware): BehaviorMatcher.EnrollmentStep =
        attempts.fold(BehaviorMatcher.EnrollmentStep(emptyList())) { step, sample ->
            requireNotNull(step.advance(sample, source, policy))
        }

    @Test fun stableSourcesAndLegacyContractsDoNotAcquireThreeMoreSteps() {
        val stable = (0..2).map { attempt(it, 100) }
        assertEquals(stable, enroll(stable).samples)
        assertEquals(original, enroll(original, EnrollmentPolicy.STANDARD).samples)
        assertEquals(original, enroll(original, EnrollmentPolicy.ADAPTIVE).samples)
        assertEquals(original, enroll(original, source = BehaviorSource.KEYS).samples)
        val slower = listOf(attempt(0, 75), attempt(1, 75), attempt(2, 110))
        assertEquals(1, enroll(slower, EnrollmentPolicy.ADAPTIVE).additionalSamplesRequired)
    }

    @Test fun selectedBatchIsBoundedAndOnlyPublishedAfterTheLastCapture() {
        val all = original + practice
        for (count in 3..5) {
            val step = enroll(all.take(count))
            assertEquals(6 - count, step.additionalSamplesRequired)
            assertEquals(2, step.samples.size)
            for (duplicate in all.take(count)) {
                assertNull(step.advance(duplicate, hardware, EnrollmentPolicy.EXTENDED))
            }
            val next = all[count]
            assertNull(step.advance(next.copy(phrase = "abcdefghik"), hardware, EnrollmentPolicy.EXTENDED))
            assertNull(step.advance(next, BehaviorSource.KEYS, EnrollmentPolicy.EXTENDED))
            assertNull(step.advance(next, hardware, EnrollmentPolicy.ADAPTIVE))
        }
        val result = enroll(all)
        assertEquals(practice, result.samples)
        assertEquals(0, result.additionalSamplesRequired)
        assertNull(result.practiceSample)
        assertTrue(result.extendedSelection)
        assertNull(result.advance(attempt(6), hardware, EnrollmentPolicy.EXTENDED))
    }

    @Test fun incompatibleTrailingPairEndsPracticeBeforeAnImpossibleNextAttempt() {
        val fourth = attempt(3, 165)
        val fifth = attempt(4, 50)
        assertTrue(BehaviorMatcher.consistent(listOf(original.last(), fourth, fifth), hardware))
        assertFalse(BehaviorMatcher.consistent(listOf(fourth, fifth), hardware))
        assertEquals(2, enroll(original + fourth).additionalSamplesRequired)
        val fallback = enroll(original + listOf(fourth, fifth))
        assertEquals(original, fallback.samples)
        assertEquals(0, fallback.additionalSamplesRequired)
        assertFalse(fallback.extendedSelection)
    }

    @Test fun weakerPracticeKeepsTwoOriginalAnchors() {
        val last = attempt(5, 80)
        val result = enroll(original + listOf(attempt(2, 105), attempt(4, 85), last))
        assertEquals(original.drop(1) + last, result.samples)
        assertTrue(result.extendedSelection)
        assertEquals(0, result.additionalSamplesRequired)
    }

    @Test fun fallbackPreservesTheFourthAttemptWhenTheOlderPolicyReplacedTheFirst() {
        val initial = listOf(attempt(0, 125), attempt(1, 90), attempt(2, 110))
        val fourth = attempt(3, 95)
        assertEquals(3, enroll(initial).additionalSamplesRequired)
        val expected = initial.drop(1) + fourth
        assertEquals(expected, enroll(initial + fourth, EnrollmentPolicy.ADAPTIVE).samples)
        val result = enroll(initial + listOf(fourth, attempt(4), attempt(5)))
        assertEquals(expected, result.samples)
        assertFalse(result.extendedSelection)
    }

    @Test fun stableOrUnsupportedPracticeRestoresTheOrdinarySelection() {
        val result = enroll(original + (3..5).map { attempt(it) })
        assertEquals(original, result.samples)
        assertFalse(result.extendedSelection)
        assertEquals(0, result.additionalSamplesRequired)
    }
}
