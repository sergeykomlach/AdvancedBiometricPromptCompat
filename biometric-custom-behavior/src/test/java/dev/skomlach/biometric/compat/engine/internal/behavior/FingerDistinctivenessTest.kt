package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class FingerDistinctivenessTest {
    private fun writer(index: Int, count: Int = 3, slow: Boolean = false): FingerWritingBatch {
        val samples = List(count) { n ->
            List(81) { i ->
                val y = (44 + n % 3 * 0.1) * sin(i * PI / 15)
                BehaviorPoint(index * 5f + i * 3f, y.toFloat(), (10L * i + i * (n + 1) / 80) * if (slow) 4 else 1)
            }
        }
        return FingerWritingBatch(index, samples)
    }

    private val owner = writer(0)
    private val others = (1..4).map { writer(it, slow = true) }

    @Test fun repeatabilityDoesNotImplySeparationAndOrderDoesNotMatter() {
        BehaviorChallenge.enrollFingerWriting(Any(), owner.samples)!!.use {
            assertEquals(FingerProfileSuitability.REPEATABLE, it.fingerSuitability)
        }
        val similar = others + writer(5)
        // Scaling time fourfold contributes 0.20 * ln(4) / 0.16 = 1.73 tolerances.
        assertEquals(FingerDistinctiveness.NEAR_MATCH, FingerDistinctiveness.assessMark(owner, others))
        assertEquals(FingerDistinctiveness.OVERLAP, FingerDistinctiveness.assessMark(owner, similar))
        assertEquals(FingerDistinctiveness.OVERLAP, FingerDistinctiveness.assessMark(owner, similar.reversed()))
        val slower = others.map { w ->
            FingerWritingBatch(w.writerIndex, w.samples.map { row -> row.map { it.copy(timestampMs = 2 * it.timestampMs) } })
        }
        assertEquals(FingerDistinctiveness.SEPARATED_IN_SAMPLE, FingerDistinctiveness.assessMark(owner, slower))
        assertEquals(FingerDistinctiveness.NEAR_MATCH, FingerDistinctiveness.assessMark(owner, others))
    }

    @Test fun malformedIncompleteAndDuplicatedWritersCannotDemonstrateSeparation() {
        fun invalid(writers: List<FingerWritingBatch>) {
            assertEquals(FingerDistinctiveness.INSUFFICIENT_DATA, FingerDistinctiveness.assessMark(owner, writers))
        }
        invalid(others.take(3))
        invalid(others + others.first())
        invalid(others + writer(0, slow = true))
        invalid(others + writer(5, 2))
        invalid(others + writer(5) + FingerWritingBatch(6, listOf(emptyList(), emptyList(), emptyList())))
        invalid(others + FingerWritingBatch(5, owner.samples.map { trace ->
            trace.map { it.copy(timestampMs = it.timestampMs + 300, size = 0.2f) }
        }))
        invalid(others + FingerWritingBatch(5, writer(5).samples.map { trace ->
            trace.mapIndexed { i, p -> p.copy(timestampMs = if (i == trace.lastIndex) 800 else 0) }
        }))
        invalid(List(65) { writer(it + 1, slow = true) })
    }

    @Test fun boundModelIsNeitherInvokedNorBypassed() {
        val models = BehaviorModelRegistry()
        var invoked = false
        models.install(BehaviorChannel.FINGER, "a".repeat(64), 0.5f) { invoked = true; 0f }
        assertEquals(FingerDistinctiveness.INSUFFICIENT_DATA, FingerDistinctiveness.assessMark(owner, others, models))
        assertFalse(invoked)
    }

    @Test fun styleNeedsIndependentCompleteWindowsEvenOnEarlySuccess() {
        val words = writer(0, 36)
        val peers = (1..4).map { writer(it, 24, slow = true) }
        assertEquals(FingerDistinctiveness.SEPARATED_IN_SAMPLE, FingerDistinctiveness.assessStyle(words, peers))
        assertEquals(FingerDistinctiveness.OVERLAP, FingerDistinctiveness.assessStyle(words, peers + writer(6, 24)))
        assertEquals(FingerDistinctiveness.INSUFFICIENT_DATA,
            FingerDistinctiveness.assessStyle(words, peers + writer(6, 23)))
        val bad = writer(6, 24).samples.toMutableList()
        bad[23] = words.samples[2]
        assertEquals(FingerDistinctiveness.INSUFFICIENT_DATA,
            FingerDistinctiveness.assessStyle(words, peers + FingerWritingBatch(6, bad)))
    }
}
