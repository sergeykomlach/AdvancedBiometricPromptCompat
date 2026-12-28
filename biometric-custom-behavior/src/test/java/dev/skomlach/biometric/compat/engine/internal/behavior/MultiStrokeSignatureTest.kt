package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiStrokeSignatureTest {
    private fun trace(
        amplitude: Int,
        pauseMs: Long = 160L,
        pressure: Float? = 0.45f,
        origin: Long = 0L
    ) = BehaviorSample(
        BehaviorMode.SIGNATURE, null, emptyList(), emptyList(),
        (0..96).map { i ->
            val lifted = i >= 48
            BehaviorPoint(
                x = i * 2.5f,
                y = (amplitude * sin(i * PI / 24)).toFloat(),
                timestampMs = origin + i * 10L + if (lifted) pauseMs else 0L,
                pressure = pressure?.let { it + i % 5 * 0.002f },
                size = 0.1f + i % 7 * 0.001f,
                strokeId = if (lifted) 2 else 0
            )
        }
    )

    private val references = listOf(20, 38, 56).map { trace(it) }

    private fun accepts(probe: BehaviorSample, source: BehaviorSource) =
        BehaviorMatcher.matches(BehaviorMatcher.score(references, probe, source), probe, source)

    @Test fun recognizesRepeatedPenLiftsAndConsistentTimingDespiteVariationInHeight() {
        for (source in listOf(BehaviorSource.FINGER, BehaviorSource.STYLUS)) {
            assertTrue(BehaviorMatcher.consistent(references, source))
            val probe = trace(60, origin = 88_000_000_000L)
            assertEquals(BehaviorQualityIssue.NONE, probe.qualityIssue())
            assertEquals(0.905f, BehaviorMatcher.score(references, probe, source).total, 0f)
            assertTrue(accepts(probe, source))
            assertTrue(accepts(probe.copy(strokePoints = probe.strokePoints.map {
                it.copy(strokeId = it.strokeId + 7)
            }), source))
        }
    }

    @Test fun strongMultiStrokeShapeStillNeedsPlausibleTiming() {
        val refs = listOf(36, 38, 40).map { trace(it, pressure = null) }
        val probe = trace(39, pressure = null)
        for (source in listOf(BehaviorSource.FINGER, BehaviorSource.STYLUS)) {
            fun matches(sample: BehaviorSample) =
                BehaviorMatcher.matches(BehaviorMatcher.score(refs, sample, source), sample, source)

            assertTrue(BehaviorMatcher.consistent(refs, source))
            assertTrue(matches(probe))
            for (scale in listOf(0L, 4L)) {
                val retimed = probe.copy(strokePoints = probe.strokePoints.map {
                    it.copy(timestampMs = it.timestampMs * scale)
                })
                assertFalse("An implausible duration must not pass on shape alone", matches(retimed))
            }
        }
    }

    @Test fun contactCanConfirmBothSidesOfTheShapeCutoff() {
        val refs = listOf(36, 38, 40).map { trace(it) }
        for (amplitude in listOf(51, 53)) {
            val probe = trace(amplitude)
            val score = BehaviorMatcher.score(refs, probe, BehaviorSource.FINGER)
            assertEquals(0.905f, score.total, 0f)
            val noContact = trace(amplitude, pressure = null)
            val unsupported = BehaviorMatcher.score(refs, noContact, BehaviorSource.FINGER)
            assertFalse(BehaviorMatcher.matches(unsupported, noContact, BehaviorSource.FINGER))
        }
    }

    @Test fun enrollmentRequiresMotionTimeInEverySignature() {
        val sample = trace(39)
        val sameInstant = sample.copy(strokePoints = sample.strokePoints.map { it.copy(timestampMs = 42L) })
        assertFalse(BehaviorMatcher.consistent(listOf(sameInstant), BehaviorSource.STYLUS))
        assertFalse(BehaviorMatcher.consistent(listOf(sample, sameInstant), BehaviorSource.FINGER))
    }

    @Test fun strongTypingDoesNotRescueRetimedMultiStrokeSignature() {
        fun combined(amplitude: Int, scale: Long): BehaviorSample {
            val trace = trace(amplitude)
            return trace.copy(
                mode = BehaviorMode.COMBINED,
                phrase = "abcde",
                keyDownTimesMs = listOf(0L, 151L, 305L, 510L, 680L),
                keyUpTimesMs = listOf(40L + amplitude, 204L, 381L, 568L, 732L),
                strokePoints = trace.strokePoints.map { it.copy(timestampMs = 900L + scale * it.timestampMs) }
            )
        }
        val refs = listOf(36, 38, 40).map { combined(it, 1L) }
        val source = BehaviorSource.KEYS_FINGER
        assertTrue(BehaviorMatcher.consistent(refs, source))
        fun matches(sample: BehaviorSample) =
            BehaviorMatcher.matches(BehaviorMatcher.score(refs, sample, source), sample, source)
        assertTrue(matches(combined(39, 1L)))
        assertFalse(matches(combined(39, 4L)))
    }

    @Test fun weakShapeNeedsMeasuredContactAndCompatiblePauses() {
        for (source in listOf(BehaviorSource.FINGER, BehaviorSource.STYLUS)) {
            assertFalse(accepts(trace(60, pressure = null), source))
            assertFalse(accepts(trace(60, pressure = 0.99f), source))
            assertFalse(accepts(trace(60, pauseMs = 1800L), source))
            assertFalse(accepts(trace(60, pauseMs = 0L), source))
            assertFalse(accepts(trace(-60), source))
        }
    }

    @Test fun contactEvidenceMustComeFromTheMeasuredTool() {
        val probe = trace(60)
        fun withContact(change: (BehaviorPoint) -> BehaviorPoint) =
            probe.copy(strokePoints = probe.strokePoints.map(change))

        val noArea = withContact { it.copy(size = null) }
        assertFalse(accepts(noArea, BehaviorSource.FINGER))
        assertTrue(accepts(noArea, BehaviorSource.STYLUS))
        assertFalse(accepts(withContact { it.copy(size = 0.103f) }, BehaviorSource.FINGER))
        assertFalse(accepts(withContact { it.copy(size = it.size!! * 1.1f) }, BehaviorSource.FINGER))
        assertFalse(accepts(withContact { it.copy(pressure = 0.454f) }, BehaviorSource.STYLUS))
        assertFalse(accepts(probe, BehaviorSource.RAW))
    }

    @Test fun aSmallAreaDifferenceStillCountsTowardsTheTotalCost() {
        val source = BehaviorSource.FINGER
        val refs = listOf(0.44f, 0.45f, 0.46f).map { trace(60, pressure = it) }
        assertTrue(BehaviorMatcher.consistent(refs, source))
        // Isolate the contact cost with equal motion and a fixed set of borderline shape scores.
        val scores = listOf(0.80f, 0.80f, 0.80f)
        val probe = trace(60, pressure = 0.615f)
        val wider = probe.copy(strokePoints = probe.strokePoints.map { it.copy(size = it.size!! + 0.004f) })
        assertTrue(MultiStrokeSignatureMatcher.corroborates(refs, probe, scores, source))
        assertFalse(MultiStrokeSignatureMatcher.corroborates(refs, wider, scores, source))
    }

    @Test fun samePathAtAnotherTempoCannotBeRescuedBySimilarContact() {
        val probe = trace(60)
        val slower = probe.copy(strokePoints = probe.strokePoints.map {
            it.copy(timestampMs = it.timestampMs * 5 / 4)
        })
        assertFalse(accepts(slower, BehaviorSource.FINGER))
        assertFalse(accepts(slower, BehaviorSource.STYLUS))
    }

    @Test fun travelBetweenStrokesDoesNotAddInkVelocity() {
        val points = trace(60).strokePoints
        // The horizontal span still determines the scale after translating just the second stroke.
        val shifted = points.map { if (it.strokeId == 0) it else it.copy(y = it.y + 20f) }
        val motion = requireNotNull(SignatureMotion.from(points))
        assertEquals(0.0, motion.distanceTo(requireNotNull(SignatureMotion.from(shifted))), 1e-5)
    }

    @Test fun aSingleMatchingStrokeCountIsInsufficient() {
        val probe = trace(60)
        val changed = references.mapIndexed { index, ref ->
            if (index == 0) ref else ref.copy(strokePoints = ref.strokePoints.mapIndexed { i, point ->
                if (i > 85) point.copy(strokeId = 4) else point
            })
        }
        val source = BehaviorSource.FINGER
        assertTrue(BehaviorMatcher.consistent(changed, source))
        assertFalse(BehaviorMatcher.matches(BehaviorMatcher.score(changed, probe, source), probe, source))
    }
}
