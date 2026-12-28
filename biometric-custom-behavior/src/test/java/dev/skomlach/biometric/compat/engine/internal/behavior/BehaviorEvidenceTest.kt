package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class BehaviorEvidenceTest {
    @Test fun unavailableOrMixedSignalsNeverReuseThePreviousVerdict() {
        val session = BehaviorRiskSession()
        val first = session.evidence(ContinuousTypingSignal.RECHECK, BehaviorRiskLevel.LOW)!!
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, first.verdict)
        assertEquals(mapOf("verdict" to "INSUFFICIENT_DATA", "risk" to "LOW"), first.toPayload())
        assertEquals(BehaviorVerdict.REJECTED, session.evidence(ContinuousTypingSignal.RECHECK)?.verdict)
        assertNull(session.evidence(ContinuousTypingSignal.CONSISTENT))
        val writing = BehaviorRiskSession()
        assertEquals(BehaviorVerdict.RECOGNIZED, writing.evidence(HandwritingSignal.CONSISTENT)?.verdict)
        assertNull(writing.evidence(ContinuousTypingSignal.READY))
        assertNull(writing.evidence(HandwritingSignal.CONSISTENT))
    }

    @Test fun explicitEvidenceUsesTheSameDecisionAndContainsNoSample() {
        fun mark(n: Int) = List(81) { i ->
            BehaviorPoint(i * 3f, (sin(i * PI / 15) * (44 + n * 0.1)).toFloat(),
                10L * i + i * n / 80, 0.5f + i / 500f)
        }
        val sample = BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), mark(4))
        fun enrolled() = BehaviorChallenge.enrollSignature(HandwritingTool.STYLUS, (1..3).map(::mark))!!
        val expected = enrolled().use { it.observe(sample, BehaviorChannel.STYLUS) }
        enrolled().use {
            val result = it.evidence(sample, BehaviorChannel.STYLUS)!!
            assertEquals(expected, result.verdict)
            assertEquals(BehaviorQualityIssue.NONE, result.quality)
            assertEquals(setOf("verdict", "quality", "imitationRisk"), result.toPayload().keys)
            assertNull(it.evidence(sample, BehaviorChannel.STYLUS))
            assertNull(it.evidence(sample.copy(strokePoints = mark(5)), BehaviorChannel.STYLUS))
        }
    }
}
