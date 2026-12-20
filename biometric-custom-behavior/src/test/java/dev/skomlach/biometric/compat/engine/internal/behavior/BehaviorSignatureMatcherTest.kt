package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BehaviorSignatureMatcherTest {
    private fun sample(height: Int, step: Long = 10L, origin: Long = 0L) = BehaviorSample(
        BehaviorMode.SIGNATURE, null, emptyList(), emptyList(),
        (0..96).map { i ->
            BehaviorPoint(i * 2.5f, (height * sin(i * PI / 24)).toFloat(), origin + step * i)
        }
    )

    private val varied = listOf(20, 38, 56).map { sample(it) }

    private fun accepts(refs: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource) =
        BehaviorMatcher.matches(BehaviorMatcher.score(refs, probe, source), probe, source)

    @Test fun recognizesConsistentMotionDespiteVariationInLoopHeight() {
        for (source in listOf(BehaviorSource.STYLUS, BehaviorSource.FINGER)) {
            assertTrue(BehaviorMatcher.consistent(varied, source))
            val probe = sample(60, origin = 8_000_000_000L)
            assertEquals(BehaviorQualityIssue.NONE, probe.qualityIssue())
            assertTrue(accepts(varied, probe, source))
            assertTrue(accepts(varied.reversed(), probe, source))
            assertFalse(accepts(varied.take(2), probe, source))
        }
    }

    @Test fun similarShapeCannotMaskAnUnrelatedTempoOrDirection() {
        val tight = listOf(36, 38, 40).map { sample(it) }
        val source = BehaviorSource.FINGER
        assertTrue(accepts(tight, sample(39), source))
        assertFalse(accepts(tight, sample(39, step = 25L), source))
        assertFalse(accepts(tight, sample(-39), source))
        assertFalse(accepts(tight, sample(39, step = 0L), source))
    }

    @Test fun shapeVariationNeedsStrongerMotionAgreementThanACloseShape() {
        val source = BehaviorSource.FINGER
        assertTrue(accepts(varied, sample(38, step = 12), source))
        assertFalse(accepts(varied, sample(60, step = 12), source))
        val five = listOf(20, 30, 38, 45, 56).map { sample(it) }
        assertTrue(BehaviorMatcher.consistent(five, source))
        assertTrue(accepts(five, sample(40), source))
        assertFalse(accepts(five, sample(40, step = 25), source))
    }

    @Test fun scoringUsesRelativeTimeAndDoesNotBridgeAnUnexpectedLift() {
        val source = BehaviorSource.STYLUS
        val probe = sample(60)
        val shifted = sample(60, origin = 88_000_000_000L)
        assertEquals(BehaviorMatcher.score(varied, probe, source), BehaviorMatcher.score(varied, shifted, source))
        val split = probe.copy(strokePoints = probe.strokePoints.mapIndexed { index, point ->
            point.copy(strokeId = if (index < 48) 0 else 1)
        })
        assertFalse(accepts(varied, split, source))
    }

    @Test fun extraPenLiftsDoNotEarnMotionCredit() {
        fun split(s: BehaviorSample) = s.copy(strokePoints = s.strokePoints.mapIndexed { i, point ->
            point.copy(strokeId = if (i < 48) 1 else 2)
        })
        val refs = varied.map(::split)
        val probe = split(sample(60))
        val shape = BehaviorScorer.signatureScores(refs, probe).sortedDescending()
        val expected = (3 * shape[0] + 2 * shape[1] + shape[2]) / 6
        val score = BehaviorMatcher.score(refs, probe, BehaviorSource.STYLUS)
        assertEquals(expected, score.total, 0.000001f)
        assertFalse(accepts(refs, probe, BehaviorSource.STYLUS))
    }
}
