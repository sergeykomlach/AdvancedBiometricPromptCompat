package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class HandwritingProfileTest {
    private val pen = HandwritingTool.STYLUS

    @Test fun temporalFeaturesNormalizeResolutionTempoAndRateWithoutBridgingLifts() {
        fun features(scale: Float, step: Int, tempo: Long, offset: Long): FloatArray? {
            val turns = PenTurns(temporal = true)
            repeat(12) {
                turns.add((0..1).flatMap { stroke ->
                    (0..240 step step).map { i ->
                        val y = if (i < 120) i else 240 - i
                        BehaviorPoint(i * scale + stroke * 1000f, y * scale,
                            i * tempo + stroke * offset, strokeId = stroke)
                    }
                })
            }
            val result = turns.window(DoubleArray(8)).dynamics
            assertNull(turns.window(DoubleArray(8)).dynamics)
            return result
        }
        val reference = requireNotNull(features(1f, 10, 1, 300))
        assertEquals(288, reference.size)
        assertTrue(reference.any { it > 0f })
        assertArrayEquals(reference, features(3f, 2, 2, 5000), 1e-5f)
        val disconnected = PenTurns(temporal = true)
        disconnected.add(word(1).mapIndexed { i, p -> p.copy(strokeId = i) })
        assertNull(disconnected.window(DoubleArray(8)).dynamics)
    }

    @Test fun temporalModelRequiresItsOwnSchemaAndCannotAuthorize() {
        val refs = (1..36).map { word(it) }
        val inputs = mutableListOf<FloatArray>()
        val model = WriterEmbedding.temporal { input ->
            assertEquals(288, input.size)
            inputs += input
            FloatArray(64).apply { this[0] = inputs.size * .001f }
        }
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        assertNull(model.project(WritingWindow(DoubleArray(8), DoubleArray(144)).apply { speeds = DoubleArray(96) }))
        val profile = requireNotNull(mode.enrollWithWriterEmbedding(refs, pen, model))
        assertEquals(3, inputs.size)
        val probes = (51..74).map { n -> word(n).map { it.copy(pressure = if (n <= 62) .68f else .92f) } }
        val baseline = requireNotNull(mode.enrollWithPenTurns(refs, pen)).use { old ->
            probes.map { old.observe(it, pen) }
        }
        assertEquals(HandwritingSignal.RECHECK, baseline.last())
        val results = probes.map { profile.observe(it, pen) }
        assertEquals(baseline, results)
        assertEquals(4, inputs.size)
        assertFalse(results.contains(HandwritingSignal.CONSISTENT))
        assertTrue(inputs.all { vector -> vector.all { it == 0f } })
        profile.close()
        assertFalse(profile.writerRecoverySuggested)
        assertNull(mode.enrollWithWriterEmbedding(refs, pen, WriterEmbedding.temporal { FloatArray(64) }))
    }

    private fun word(n: Int, step: Int = 10, cycles: Int = 3) = List(121) { i ->
        BehaviorPoint(
            x = i * 2.5f,
            y = (sin(i * PI * cycles / 60) * (40 + n % 4) + sin(i * PI / 30) * n / 40).toFloat(),
            timestampMs = i * step.toLong(),
            pressure = .5f + i % 6 * .01f,
            strokeId = if (i < 60) 0 else 1
        )
    }

    // Preserve movement speed and bend but change the slant across the two prompt sets.
    private fun fingerWord(n: Int, rotated: Boolean = false) = List(81) { i ->
        val x = 3f * i
        // Three different enrollment windows. Place the probes between the first two.
        val offset = when (n) {
            in 1..12 -> -3
            in 13..24 -> 0
            in 25..36 -> 3
            else -> -1
        }
        val y = (x + (35 + offset + n % 4) * sin(i * PI / 10)).toFloat().coerceIn(0f, 240f)
        BehaviorPoint(n + if (rotated) -y else x, if (rotated) x else y, 10L * i)
    }

    @Test fun enrollmentSuitabilityCannotLearnFromLaterWindowsOrSurviveClose() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val finger = HandwritingTool.FINGER
        val refs = (1..36).map { fingerWord(it) }
        val profile = requireNotNull(mode.enrollWithFingerStyle(refs, finger))
        assertEquals(FingerProfileSuitability.REPEATABLE, profile.fingerSuitability)
        for (n in 37..60) profile.observe(fingerWord(n).map { it.copy(timestampMs = it.timestampMs * 3) }, finger)
        assertEquals(FingerProfileSuitability.REPEATABLE, profile.fingerSuitability)
        profile.close()
        assertNull(profile.fingerSuitability)
        val slower = refs.mapIndexed { index, row ->
            if (index < 24) row else row.map { it.copy(timestampMs = it.timestampMs * 2) }
        }
        requireNotNull(mode.enrollWithFingerStyle(slower, finger)).use {
            assertEquals(FingerProfileSuitability.UNSTABLE, it.fingerSuitability)
        }
        val shortStrokes = refs.map { word ->
            word.mapIndexed { i, point -> point.copy(strokeId = i / 4) }
        }
        requireNotNull(mode.enrollWithFingerStyle(shortStrokes, finger)).use {
            assertEquals(FingerProfileSuitability.INSUFFICIENT_DATA, it.fingerSuitability)
        }
        requireNotNull(mode.enroll(refs, pen)).use { assertNull(it.fingerSuitability) }
    }

    @Test fun fingerStyleRequiresTwoMatchingWindowsAndNeverChangesARecheckToConsistency() {
        val refs = (1..36).map { fingerWord(it) }
        val finger = HandwritingTool.FINGER
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        assertNull(mode.enrollWithFingerStyle(refs, pen))
        assertNull(HandwritingMode.HANDWRITING.enrollWithFingerStyle(refs.take(3), finger))
        assertNull(mode.enrollWithFingerStyle(refs.dropLast(1), finger))
        val probes = (37..60).map { fingerWord(it, true) }
        val ordinary = requireNotNull(mode.enroll(refs, finger)).use { profile ->
            probes.map { profile.observe(it, finger) }
        }
        assertFalse(ordinary.contains(HandwritingSignal.CONSISTENT))
        val profile = requireNotNull(mode.enrollWithFingerStyle(refs, finger))
        for (probe in probes.dropLast(1)) {
            assertEquals(HandwritingSignal.COLLECTING, profile.observe(probe, finger))
            assertFalse(profile.fingerStyleRecoverySuggested)
        }
        assertEquals(HandwritingSignal.RECHECK, profile.observe(probes.last(), finger))
        assertTrue(profile.fingerStyleRecoverySuggested)
        assertFalse(profile.writerRecoverySuggested)
        assertEquals(HandwritingSignal.COLLECTING, profile.observe(fingerWord(61), finger))
        assertFalse(profile.fingerStyleRecoverySuggested)
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(fingerWord(62), pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(fingerWord(63), finger))
    }

    @Test fun fingerStyleRejectsReadingsOnlyReplayAndResetsAfterOneContradictoryWindow() {
        val refs = (1..36).map { fingerWord(it) }
        val finger = HandwritingTool.FINGER
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val replay = refs.first().map { it.copy(pressure = .2f, size = .2f) }
        assertNull(mode.enrollWithFingerStyle(refs.dropLast(1) + listOf(replay), finger))
        requireNotNull(mode.enrollWithFingerStyle(refs, finger)).use { profile ->
            for (i in 37..60) {
                val points = fingerWord(i, true)
                val result = profile.observe(if (i < 49) points else
                    points.map { it.copy(timestampMs = it.timestampMs * 3) }, finger)
                if (i == 60) assertEquals(HandwritingSignal.RECHECK, result)
            }
            assertFalse(profile.fingerStyleRecoverySuggested)
            var signal = HandwritingSignal.COLLECTING
            for (i in 61..72) signal = profile.observe(fingerWord(i), finger)
            assertEquals(HandwritingSignal.CONSISTENT, signal)
            assertFalse(profile.fingerStyleRecoverySuggested)
            assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(replay, finger))
        }
    }

    @Test fun relativeMotionComparesBothDistributionsWithoutUsingLetterDirection() {
        val a = FloatArray(288)
        val b = FloatArray(288)
        for (phase in 0 until 12) {
            val start = phase * 24
            a[start] = 1f
            b[start + 3] = 1f
            a[start + 12] = 1f
            b[start + 12] = 1f
            a[start + 18] = 1f
            b[start + 18] = 1f
        }
        assertEquals(0.0, StrokeDynamics.motionDistanceSquared(a, b), 0.0)
        for (phase in 0 until 12) {
            b[phase * 24 + 12] = 0f
            b[phase * 24 + 13] = 1f
        }
        assertEquals(0.5, StrokeDynamics.motionDistanceSquared(a, b), 0.0)
        for (phase in 0 until 12) {
            b[phase * 24 + 18] = 0f
            b[phase * 24 + 19] = 1f
        }
        assertEquals(1.0, StrokeDynamics.motionDistanceSquared(a, b), 0.0)
    }

    @Test fun fixedPhraseIsBoundToEnrollmentAndTool() {
        val input = (1..3).map { word(it).toMutableList() }
        val profile = requireNotNull(HandwritingMode.HANDWRITING.enroll(input, pen))
        input.forEach { it.clear() }
        assertEquals(HandwritingSignal.CONSISTENT, profile.observe(word(4), pen))
        assertEquals(HandwritingSignal.RECHECK, profile.observe(word(6, cycles = 9), pen))
        assertEquals(HandwritingSignal.RECHECK, profile.observe(word(7, step = 40), pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(8), HandwritingTool.FINGER))
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(9), pen))
    }

    @Test fun adaptiveEnrollmentCanReplaceOneOutlierButNeverUnlocksItsReplay() {
        val mode = HandwritingMode.HANDWRITING
        val pair = listOf(word(1), word(2))
        val bad = word(3).map { it.copy(x = -it.x) }
        val original = pair + listOf(bad)
        assertNull(mode.enroll(original, pen))
        assertSame(FixedWordEnrollment.NeedsSample, mode.enrollAdaptive(original, pen))
        assertSame(FixedWordEnrollment.Rejected, mode.enrollAdaptive(original + listOf(bad), pen))
        val words = original + listOf(word(4))
        assertNull(mode.enroll(words, pen))
        val result = mode.enrollAdaptive(words, pen) as FixedWordEnrollment.Ready
        result.profile.use {
            assertEquals(HandwritingSignal.CONSISTENT, it.observe(word(5), pen))
            assertEquals(HandwritingSignal.UNAVAILABLE, it.observe(bad, pen))
            assertEquals(HandwritingSignal.UNAVAILABLE, it.observe(word(6), pen))
        }
    }

    @Test fun neverRequestsExtraWordsOnStableMalformedOrUnrecoverableEnrollment() {
        val mode = HandwritingMode.HANDWRITING
        val valid = (1..3).map { word(it) }
        val result = mode.enrollAdaptive(valid, pen) as FixedWordEnrollment.Ready
        result.profile.close()
        val rejected = FixedWordEnrollment.Rejected
        assertSame(rejected, mode.enrollAdaptive(valid, HandwritingTool.FINGER))
        assertSame(rejected, HandwritingMode.CONTINUOUS_HANDWRITING.enrollAdaptive(valid, pen))
        assertSame(rejected, mode.enrollAdaptive(valid + listOf(word(4)), pen))
        assertSame(rejected, mode.enrollAdaptive(valid.take(2), pen))
        assertSame(rejected, mode.enrollAdaptive(valid.take(2) + listOf(word(1)), pen))
        assertSame(rejected, mode.enrollAdaptive(valid.take(2) + listOf(word(3).reversed()), pen))
        val incompatible = listOf(word(1), word(2).map { it.copy(x = -it.x) },
            word(3).map { it.copy(x = it.y, y = it.x) })
        assertSame(rejected, mode.enrollAdaptive(incompatible, pen))
    }

    @Test fun changingOnlyLiftDurationCannotAlterStrokeVelocity() {
        fun motion(delay: Long): FixedWordMotion? {
            val points = word(1).map { if (it.strokeId == 0) it else it.copy(timestampMs = it.timestampMs + delay) }
            return FixedWordMotion.from(BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), points))
        }
        val cost = requireNotNull(motion(0)!!.compare(motion(150)!!, 1f))
        assertEquals(0.0, cost.velocity, 1e-9)
        assertTrue(cost.pause > 0)
        assertNull(motion(-10))
    }

    @Test fun alignedStrokesAreOptInAndCannotConfirmAnUnrelatedPause() {
        val mode = HandwritingMode.HANDWRITING
        fun trace(n: Int, step: Int = 10, offset: Int = 0, gap: Int = 0) = word(n, step).map {
            if (it.strokeId == 0) it.copy(pressure = null)
            else it.copy(y = it.y + offset, timestampMs = it.timestampMs + gap, pressure = null)
        }
        val trusted = listOf(trace(1), trace(2), trace(3, step = 20))
        val probe = trace(4, offset = 36)
        requireNotNull(mode.enroll(trusted, pen)).use {
            assertEquals(HandwritingSignal.RECHECK, it.observe(probe, pen))
        }
        val result = mode.enrollAdaptive(trusted, pen) as FixedWordEnrollment.Ready
        result.profile.use {
            assertEquals(HandwritingSignal.CONSISTENT, it.observe(probe, pen))
            assertEquals(HandwritingSignal.RECHECK, it.observe(trace(5, offset = 36, gap = 500), pen))
            assertEquals(HandwritingSignal.UNAVAILABLE, it.observe(trace(6), HandwritingTool.FINGER))
        }
    }

    @Test fun aRetryRequiresTwoCompatibleTimedStrokesAndIsBounded() {
        val mode = HandwritingMode.HANDWRITING
        val outlier = word(3).map { it.copy(x = -it.x) }
        val words = listOf(word(1), word(2), outlier)
        val single = words.map { trace -> trace.map { it.copy(strokeId = 0) } }
        assertSame(FixedWordEnrollment.Rejected, mode.enrollAdaptive(single, pen))
        val unstable = listOf(word(1), word(2, step = 30), outlier)
        assertSame(FixedWordEnrollment.Rejected, mode.enrollAdaptive(unstable, pen))
        val extra = word(4).map { it.copy(x = -it.x) }
        assertSame(FixedWordEnrollment.Rejected, mode.enrollAdaptive(words + listOf(extra), pen))
        assertSame(FixedWordEnrollment.Rejected, mode.enrollAdaptive(words + listOf(extra, word(5)), pen))
        val replay = outlier.map { it.copy(timestampMs = it.timestampMs + 1000, strokeId = it.strokeId + 1) }
        assertSame(FixedWordEnrollment.Rejected, mode.enrollAdaptive(words + listOf(replay), pen))
    }

    @Test fun corroborationOfShiftedSecondStrokeIsOptInAndStylusOnly() {
        fun trace(n: Int, offset: Int) = word(n).map {
            it.copy(y = it.y + if (it.strokeId == 1) offset else 0, pressure = null)
        }
        fun signature(points: List<BehaviorPoint>) =
            BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), points)

        val refs = (1..3).map { trace(it, 0) }
        val probe = trace(4, 36)
        val sample = signature(probe)
        for (modelBound in listOf(false, true)) {
            val score = BehaviorMatcher.score(refs.map(::signature), sample, BehaviorSource.STYLUS, modelBound)
            assertFalse(BehaviorMatcher.matches(score, sample, BehaviorSource.STYLUS))
        }
        val mode = HandwritingMode.HANDWRITING
        assertEquals(HandwritingSignal.CONSISTENT, mode.enroll(refs, pen)?.observe(probe, pen))
        val finger = HandwritingTool.FINGER
        assertEquals(HandwritingSignal.RECHECK, mode.enroll(refs, finger)?.observe(probe, finger))
    }

    @Test fun twoTimingVotesNeedRealPressureVariation() {
        val refs = listOf(word(1), word(2), word(3, step = 20))
        val probe = word(4).map { it.copy(y = it.y + if (it.strokeId == 1) 36 else 0) }
        fun decision(contact: (BehaviorPoint) -> BehaviorPoint): HandwritingSignal {
            val mode = HandwritingMode.HANDWRITING
            val session = requireNotNull(mode.enroll(refs.map { it.map(contact) }, pen))
            return session.use { it.observe(probe.map(contact), pen) }
        }
        assertEquals(HandwritingSignal.CONSISTENT, decision { it })
        assertEquals(HandwritingSignal.RECHECK, decision { it.copy(pressure = null) })
        assertEquals(HandwritingSignal.RECHECK, decision { it.copy(pressure = 1f) })
    }

    @Test fun rejectsMalformedOrReplayedReferencesAndProbes() {
        val mode = HandwritingMode.HANDWRITING
        val refs = (1..3).map { word(it) }
        val shifted = refs.first().map { it.copy(timestampMs = it.timestampMs + 9000) }
        assertNull(mode.enroll(refs.take(2) + listOf(shifted), pen))
        assertNull(mode.enroll(refs.drop(1), pen))
        for (bad in listOf(
            shifted, emptyList(), List(2049) { refs[0][0] },
            word(8).toMutableList().apply { this[8] = this[8].copy(x = Float.NaN) },
            word(8).toMutableList().apply { this[8] = this[8].copy(timestampMs = 1) },
            word(8).toMutableList().apply { this[90] = this[90].copy(strokeId = 0) }
        )) {
            val profile = requireNotNull(mode.enroll(refs, pen))
            assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(bad, pen))
        }
    }

    @Test fun continuousUsesDisjointWindowsAndNeverTrainsOnProbes() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val refs = (1..mode.enrollmentWords).map { word(it) }
        val profile = requireNotNull(mode.enroll(refs, pen))
        for ((index, step) in listOf(10, 30, 10).withIndex()) {
            val start = 51 + index * mode.windowWords
            for (i in 0 until mode.windowWords) {
                val signal = profile.observe(word(start + i, step), pen)
                if (i < mode.windowWords - 1) assertEquals(HandwritingSignal.COLLECTING, signal)
                else assertEquals(if (step == 10) HandwritingSignal.CONSISTENT else HandwritingSignal.RECHECK, signal)
            }
        }
        profile.close()
        profile.close()
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(150), pen))
    }

    @Test fun borderlineWindowRequiresIndependentConfirmationAndCannotSurviveMismatch() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        fun sample(n: Int, pressure: Float) = word(n).map { it.copy(pressure = pressure) }
        val refs = (1..mode.enrollmentWords).map {
            sample(it, if (it <= 2 * mode.windowWords) .5f else .67f)
        }
        val profile = requireNotNull(mode.enroll(refs, pen))
        var n = mode.enrollmentWords
        fun window(pressure: Float): HandwritingSignal {
            repeat(mode.windowWords - 1) {
                assertEquals(HandwritingSignal.COLLECTING, profile.observe(sample(++n, pressure), pen))
            }
            return profile.observe(sample(++n, pressure), pen)
        }
        assertEquals(HandwritingSignal.COLLECTING, window(.5f))
        assertEquals(HandwritingSignal.RECHECK, window(.9f))
        assertEquals(HandwritingSignal.COLLECTING, window(.5f))
        assertEquals(HandwritingSignal.CONSISTENT, window(.5f))
        assertEquals(HandwritingSignal.COLLECTING, window(.5f))
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(sample(n, .5f), pen))
    }

    @Test fun rejectsAnAirGapAsTheOnlyTimingEvidence() {
        val input = (1..3).map { n -> word(n).map { it.copy(timestampMs = it.strokeId * 100L) } }
        assertNull(HandwritingMode.HANDWRITING.enroll(input, pen))
    }

    @Test fun penTurnsNeedTwoWindowsAndDoNotChangeDefaultSignals() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val refs = (1..mode.enrollmentWords).map { word(it) }
        val original = requireNotNull(mode.enroll(refs, pen))
        val enhanced = requireNotNull(mode.enrollWithPenTurns(refs, pen))
        val size = mode.windowWords
        for (i in 1..2 * size) {
            val input = word(mode.enrollmentWords + i).map { it.copy(pressure = .68f) }
            val old = original.observe(input, pen)
            val new = enhanced.observe(input, pen)
            assertEquals(if (i % size == 0) HandwritingSignal.RECHECK else HandwritingSignal.COLLECTING, old)
            assertEquals(if (i == 2 * size) HandwritingSignal.CONSISTENT else HandwritingSignal.COLLECTING, new)
        }
        enhanced.close()
        assertEquals(HandwritingSignal.UNAVAILABLE, enhanced.observe(word(101), pen))
    }

    @Test fun aMotionVoteCannotConfirmAStyleVote() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val refs = (1..mode.enrollmentWords).map { n ->
            word(n).map { it.copy(pressure = if (n > 2 * mode.windowWords) .67f else .5f) }
        }
        val profile = requireNotNull(mode.enrollWithPenTurns(refs, pen))
        var last = HandwritingSignal.COLLECTING
        for (i in 1..mode.windowWords) {
            last = profile.observe(word(40 + i).map { it.copy(pressure = .7f) }, pen)
        }
        assertEquals(HandwritingSignal.COLLECTING, last)
        for (i in 1..mode.windowWords) {
            last = profile.observe(word(60 + i).map { it.copy(x = -it.x, y = -it.y, pressure = .5f) }, pen)
        }
        assertEquals(HandwritingSignal.RECHECK, last)
    }

    @Test fun sparseTimingAndPenLiftsCannotSupplyTurnEvidence() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val sparse = (1..mode.enrollmentWords).map { word(it, step = 40) }
        assertNotNull(mode.enroll(sparse, pen))
        assertNull(mode.enrollWithPenTurns(sparse, pen))
        val refs = (1..mode.enrollmentWords).map { word(it) }
        assertNull(HandwritingMode.HANDWRITING.enrollWithPenTurns(refs.take(3), pen))
        assertNull(mode.enrollWithPenTurns(refs, HandwritingTool.FINGER))
        val stats = PenTurns()
        refs.forEach { stats.add(it.mapIndexed { i, p -> p.copy(strokeId = i / 3) }) }
        assertNull(stats.finish())
        refs.forEach(stats::add)
        assertNotNull(stats.finish())
        assertNull(stats.finish())
    }

    @Test fun writerModelIsOptInAndPreservesEarlyMatchesAndReplayGuards() {
        val refs = (1..36).map { word(it) }
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val inputs = mutableListOf<FloatArray>()
        val model = WriterEmbedding { input ->
            assertEquals(240, input.size)
            assertEquals(1.0, input.take(144).sumOf { it.toDouble() * it }, 1e-5)
            assertEquals(1.0, input.drop(144).sumOf { it.toDouble() * it }, 1e-5)
            inputs += input
            FloatArray(64) { inputs.size / 100f }
        }
        assertNull(mode.enrollWithWriterEmbedding(refs, HandwritingTool.FINGER, model))
        assertNull(HandwritingMode.HANDWRITING.enrollWithWriterEmbedding(refs.take(3), pen, model))
        assertNull(mode.enrollWithWriterEmbedding(refs.drop(1), pen, model))
        assertNull(mode.enrollWithWriterEmbedding(refs.dropLast(1) + listOf(refs[0]), pen, model))
        assertTrue(inputs.isEmpty())
        val profile = requireNotNull(mode.enrollWithWriterEmbedding(refs, pen, model))
        assertFalse(profile.writerRecoverySuggested)
        assertEquals(3, inputs.size)
        assertTrue(inputs.all { vector -> vector.all { it == 0f } })
        val first = (41..52).map { profile.observe(word(it), pen) }
        assertTrue(first.dropLast(1).all { it == HandwritingSignal.COLLECTING })
        assertEquals(HandwritingSignal.CONSISTENT, first.last())
        assertFalse(profile.writerRecoverySuggested)
        assertEquals(3, inputs.size)
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(refs.last(), pen))
        assertFalse(profile.writerRecoverySuggested)
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(100), pen))
        assertEquals(3, inputs.size)
    }

    @Test fun missingMalformedOrCollapsedEmbeddingsNeverEnroll() {
        val refs = (1..36).map { word(it) }
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        for (output in listOf(FloatArray(63), FloatArray(64) { 1f }, FloatArray(64) { Float.NaN })) {
            assertNull(mode.enrollWithWriterEmbedding(refs, pen, WriterEmbedding { output }))
        }
        assertNull(mode.enrollWithWriterEmbedding(refs, pen, WriterEmbedding { throw UnsatisfiedLinkError() }))
        assertNull(mode.enrollWithWriterEmbedding(refs, pen, WriterEmbedding { error("Unavailable") }))
        assertNotNull(mode.enrollWithPenTurns(refs, pen))
    }

    @Test fun modelFailureOrReentrantCloseRetiresTheProfile() {
        for (close in listOf(false, true)) {
            var calls = 0
            lateinit var profile: HandwritingProfile
            val encoder = WriterEmbedding {
                calls++
                if (calls == 4) {
                    if (close) profile.close() else error("Runtime failure")
                }
                FloatArray(64) { calls / 100f }
            }
            val mode = HandwritingMode.CONTINUOUS_HANDWRITING
            profile = requireNotNull(mode.enrollWithWriterEmbedding((1..36).map { word(it) }, pen, encoder))
            val results = (51..62).map { n -> profile.observe(word(n).map { it.copy(pressure = .68f) }, pen) }
            assertEquals(HandwritingSignal.UNAVAILABLE, results.last())
            assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(100), pen))
            assertEquals(4, calls)
        }
    }

    @Test fun writerRecoveryIsDiagnosticOnlyAndAnExtraWindowIsNotAFreeRetry() {
        fun window(signal: Double) = WritingWindow(DoubleArray(8) { if (signal == 0.0) 0.0 else .7 }, DoubleArray(144).apply {
            // The near probe misses both the .55 style and the .14 combined motion limits.
            this[0] = kotlin.math.sqrt(1 - signal * signal)
            this[1] = signal
        }).apply { speeds = DoubleArray(96) }
        val refs = List(3) { window(0.0) }
        val near = window(.25)
        val far = window(.9)
        assertEquals(HandwritingSignal.RECHECK, ContinuousEvidence(refs).observe(near))
        fun attempt(last: Float): ContinuousEvidence {
            val outputs = listOf(-.1f, 0f, .1f, 0f, last).iterator()
            val model = WriterEmbedding { FloatArray(64).apply { this[0] = outputs.next() } }
            return ContinuousEvidence(refs, model).also {
                assertTrue(it.prepare())
                assertEquals(HandwritingSignal.COLLECTING, it.observe(near))
            }
        }
        val candidate = attempt(1f)
        assertEquals(HandwritingSignal.RECHECK, candidate.observe(window(.1)))
        assertTrue(candidate.proposedRecovery)
        assertEquals(HandwritingSignal.CONSISTENT, candidate.observe(window(0.0)))
        assertFalse(candidate.proposedRecovery)
        fun rejected(last: Float, probe: WritingWindow) {
            val evidence = attempt(last)
            assertEquals(HandwritingSignal.RECHECK, evidence.observe(probe))
            assertFalse(evidence.proposedRecovery)
        }
        rejected(1f, near)
        // The old average of 0 and 1.5 would pass the bound of one.
        rejected(1.5f, window(.1))
        rejected(3f, window(0.0))
        rejected(0f, far)
    }

    @Test fun repeatedWindowIsNotFreshEvidence() {
        val mode = HandwritingMode.CONTINUOUS_HANDWRITING
        val profile = requireNotNull(mode.enroll((1..mode.enrollmentWords).map { word(it) }, pen))
        assertEquals(HandwritingSignal.COLLECTING, profile.observe(word(71), pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(71), pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, profile.observe(word(72), pen))
    }

    @Test fun oldAuthenticationAndMonitorModesHaveNoNewFallback() {
        assertEquals(listOf("TYPING", "SIGNATURE", "COMBINED"), BehaviorMode.entries.map { it.name })
        assertEquals(listOf("CONTINUOUS_TYPING"), BehaviorMonitorMode.entries.map { it.name })
    }

    private fun ink(n: Int, step: Int = 10, offset: Int = 0, cycles: Int = 3) =
        word(n, step, cycles).map { it.copy(y = it.y + if (it.strokeId == 1) offset else 0, pressure = null) }

    private fun session(
        numbers: IntRange, id: Long = 1, owner: Long = 10, surface: Long = 20,
        tool: HandwritingTool = pen, confirmation: Long? = 2
    ) = FixedWordChallenge.TrustedSession(
        owner, surface, id, tool, FixedWordChallenge.Word(1, numbers.map { ink(it) }),
        confirmation?.let { prompt -> FixedWordChallenge.Word(prompt, numbers.map { ink(it, cycles = 5) }) }
    )

    @Test fun strokeWeightsComeFromRepeatabilityAndDoNotDiscardUnstableStrokes() {
        fun motion(n: Int, scale: Long): FixedWordMotion? {
            val trace = ink(n).map {
                if (it.strokeId == 0) it else it.copy(timestampMs = 600 + (it.timestampMs - 600) * scale)
            }
            return FixedWordMotion.from(requireNotNull(HandwritingProfile.capture(trace)))
        }
        val refs = listOf(motion(1, 1), motion(2, 1), motion(3, 3))
        val weights = requireNotNull(FixedWordMotion.stability(refs))
        assertTrue(weights[0] > weights[1] && weights[1] > 0)
        assertEquals(1.0, weights.average(), 1e-9)
        assertArrayEquals(weights, FixedWordMotion.stability(refs.reversed()), 1e-9)
        assertNull(FixedWordMotion.stability(refs.take(2) + listOf(null)))
    }

    @Test fun secondWordIsSingleUseAndCannotSupplyItsOwnConfirmation() {
        val borderline = ink(26, step = 15, offset = 36)
        val strong = ink(5, cycles = 5)
        val one = requireNotNull(FixedWordChallenge.enroll(session(1..3, confirmation = null)))
        assertEquals(HandwritingSignal.RECHECK, one.observe(1, borderline, pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, one.observe(1, strong, pen))
        fun pending() = requireNotNull(FixedWordChallenge.enroll(session(1..3))).also {
            assertEquals(HandwritingSignal.COLLECTING, it.observe(1, borderline, pen))
        }
        val success = pending()
        assertEquals(HandwritingSignal.CONSISTENT, success.observe(2, strong, pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, success.observe(2, strong, pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, pending().observe(1, strong, pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, pending().observe(2, strong, HandwritingTool.FINGER))
        assertEquals(HandwritingSignal.UNAVAILABLE, pending().observe(2, ink(2), pen))
        val replay = borderline.map { it.copy(timestampMs = it.timestampMs + 900) }
        assertEquals(HandwritingSignal.UNAVAILABLE, pending().observe(2, replay, pen))
        val closed = pending()
        closed.close()
        assertEquals(HandwritingSignal.UNAVAILABLE, closed.observe(2, strong, pen))
        val mismatch = pending()
        assertEquals(HandwritingSignal.RECHECK, mismatch.observe(2, ink(9, cycles = 9), pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, mismatch.observe(2, strong, pen))
    }

    @Test fun ordinarilyAcceptedSecondWordWithoutReliableStrokeTimingCannotConfirm() {
        val trusted = session(1..3)
        val second = ink(5, cycles = 5).toMutableList()
        second[45] = second[45].copy(timestampMs = second[44].timestampMs)
        val original = HandwritingMode.HANDWRITING.enrollAdaptive(trusted.second!!.samples, pen)
        (original as FixedWordEnrollment.Ready).profile.use {
            assertEquals(HandwritingSignal.CONSISTENT, it.observe(second, pen))
        }
        val challenge = requireNotNull(FixedWordChallenge.enroll(trusted))
        assertEquals(HandwritingSignal.COLLECTING, challenge.observe(1, ink(26, 15, 36), pen))
        assertEquals(HandwritingSignal.RECHECK, challenge.observe(2, second, pen))
    }

    @Test fun crossSessionEvidenceRequiresTheSameTrustedContextAndFreshCaptures() {
        val first = session(1..2)
        val later = session(3..4, id = 2)
        for (invalid in listOf(
            session(3..4), session(3..4, 2, owner = 11), session(3..4, 2, surface = 21),
            session(3..4, 2, tool = HandwritingTool.FINGER), session(3..4, 2, confirmation = 3),
            session(3..4, 2, confirmation = null), session(2..3, 2), session(3..5, 2), session(3..2, 2)
        )) assertNull(FixedWordChallenge.enroll(first, invalid))
        assertNull(FixedWordChallenge.enroll(session(1..3, confirmation = 1)))
        assertNull(FixedWordChallenge.enroll(session(1..3, tool = HandwritingTool.FINGER)))
        assertNull(FixedWordChallenge.enroll(FixedWordChallenge.TrustedSession(10, 20, 1, pen,
            first.first, FixedWordChallenge.Word(2, first.first.samples)), later))
        val four = requireNotNull(FixedWordChallenge.enroll(first, later))
        assertEquals(HandwritingSignal.UNAVAILABLE, four.observe(1, ink(4), pen))
        val probe = ink(7, step = 11, offset = 48)
        val single = requireNotNull(FixedWordChallenge.enroll(session(1..3, confirmation = null)))
        assertEquals(HandwritingSignal.RECHECK, single.observe(1, probe, pen))
        val multi = requireNotNull(FixedWordChallenge.enroll(first, session(3..3, id = 2)))
        assertEquals(HandwritingSignal.CONSISTENT, multi.observe(1, probe, pen))
    }

    private fun challengeWord(prompt: Int, borderline: Boolean = false): List<BehaviorPoint> {
        val word = if (borderline) ink(26, 15, 36) else ink(5)
        return word.map { it.copy(x = it.x + 400 * prompt) }
    }

    private fun sequence(
        count: Int = 5,
        samples: IntRange = 1..3,
        id: Long = 1,
        owner: Long = 10
    ) = FixedWordChallenge.SequenceSession(owner, 20, id, pen, (1..count).map { prompt ->
        FixedWordChallenge.Word(prompt.toLong(), samples.map { n ->
            ink(n).map { it.copy(x = it.x + 400 * prompt) }
        })
    })

    @Test fun longerChallengePreservesEarlyDecisionsAndClosesAfterSuccess() {
        val first = requireNotNull(FixedWordChallenge.enrollSequence(sequence()))
        assertEquals(1L, first.nextPromptId)
        assertEquals(HandwritingSignal.CONSISTENT, first.observe(1, challengeWord(1), pen))
        assertNull(first.nextPromptId)
        assertEquals(HandwritingSignal.UNAVAILABLE, first.observe(2, challengeWord(2), pen))
        val second = requireNotNull(FixedWordChallenge.enrollSequence(sequence()))
        assertEquals(HandwritingSignal.COLLECTING, second.observe(1, challengeWord(1, true), pen))
        assertEquals(2L, second.nextPromptId)
        assertEquals(HandwritingSignal.CONSISTENT, second.observe(2, challengeWord(2), pen))
        assertNull(second.nextPromptId)
    }

    @Test fun twoIndependentLaterVotesCanFinishOnThirdFourthOrFifthWord() {
        for (last in 3..5) {
            val challenge = requireNotNull(FixedWordChallenge.enrollSequence(sequence()))
            for (prompt in 1..last) {
                assertEquals(prompt.toLong(), challenge.nextPromptId)
                // At word two, an ordinary match without reliable timing cannot finish the challenge.
                val input = if (prompt == 2) challengeWord(prompt).toMutableList().apply {
                    this[45] = this[45].copy(timestampMs = this[44].timestampMs)
                } else challengeWord(prompt, borderline = prompt != last)
                val expected = if (prompt == last) HandwritingSignal.CONSISTENT else HandwritingSignal.COLLECTING
                assertEquals(expected, challenge.observe(prompt.toLong(), input, pen))
            }
            assertNull(challenge.nextPromptId)
        }
    }

    @Test fun impossibleOrContradictorySequenceStopsBeforeTheLimit() {
        for (limit in 3..5) {
            val challenge = requireNotNull(FixedWordChallenge.enrollSequence(sequence(limit)))
            for (prompt in 1 until limit) {
                val expected = if (prompt == limit - 1) HandwritingSignal.RECHECK else HandwritingSignal.COLLECTING
                assertEquals(expected, challenge.observe(prompt.toLong(), challengeWord(prompt, true), pen))
            }
            assertNull(challenge.nextPromptId)
        }
        val challenge = requireNotNull(FixedWordChallenge.enrollSequence(sequence()))
        assertEquals(HandwritingSignal.COLLECTING, challenge.observe(1, challengeWord(1, true), pen))
        assertEquals(HandwritingSignal.RECHECK, challenge.observe(2, ink(5, cycles = 9), pen))
        assertNull(challenge.nextPromptId)
    }

    @Test fun weakerFirstWordRequiresTwoIndependentStrictMatches() {
        val weak = ink(26, step = 24, offset = 36).map { it.copy(x = it.x + 400) }
        val words = sequence(3).words
        val pair = FixedWordChallenge.TrustedSession(10, 20, 1, pen, words[0], words[1])
        assertEquals(HandwritingSignal.RECHECK, FixedWordChallenge.enroll(pair)?.observe(1, weak, pen))
        fun ordinary(prompt: Int) = challengeWord(prompt).toMutableList().apply {
            this[45] = this[45].copy(timestampMs = this[44].timestampMs)
        }
        val impossible = requireNotNull(FixedWordChallenge.enrollSequence(sequence(3)))
        assertEquals(HandwritingSignal.COLLECTING, impossible.observe(1, weak, pen))
        assertEquals(HandwritingSignal.RECHECK, impossible.observe(2, ordinary(2), pen))
        assertNull(impossible.nextPromptId)
        for (strict in listOf(false, true)) {
            val challenge = requireNotNull(FixedWordChallenge.enrollSequence(sequence(3)))
            assertEquals(HandwritingSignal.COLLECTING, challenge.observe(1, weak, pen))
            assertEquals(HandwritingSignal.COLLECTING, challenge.observe(2, challengeWord(2), pen))
            val third = if (strict) challengeWord(3) else ordinary(3)
            val expected = if (strict) HandwritingSignal.CONSISTENT else HandwritingSignal.RECHECK
            assertEquals(expected, challenge.observe(3, third, pen))
            assertNull(challenge.nextPromptId)
        }
        val borderline = requireNotNull(FixedWordChallenge.enrollSequence(sequence(3)))
        assertEquals(HandwritingSignal.COLLECTING, borderline.observe(1, challengeWord(1, true), pen))
        assertEquals(HandwritingSignal.COLLECTING, borderline.observe(2, ordinary(2), pen))
        assertEquals(HandwritingSignal.RECHECK, borderline.observe(3, ordinary(3), pen))
    }

    @Test fun everyPromptAndReplayIsBoundToTheWholeSequence() {
        val initial = sequence(samples = 1..2)
        val later = sequence(samples = 3..4, id = 2)
        fun collecting() = requireNotNull(FixedWordChallenge.enrollSequence(initial, later)).also {
            for (p in 1..2) assertEquals(HandwritingSignal.COLLECTING,
                it.observe(p.toLong(), challengeWord(p, true), pen))
        }
        val replay = challengeWord(1, true).map { it.copy(timestampMs = it.timestampMs + 500) }
        for (input in listOf(replay, later.words.last().samples.last(), emptyList())) {
            val challenge = collecting()
            assertEquals(HandwritingSignal.UNAVAILABLE, challenge.observe(3, input, pen))
            assertNull(challenge.nextPromptId)
        }
        assertEquals(HandwritingSignal.UNAVAILABLE, collecting().observe(4, challengeWord(4), pen))
        assertEquals(HandwritingSignal.UNAVAILABLE, collecting().observe(3, challengeWord(3), HandwritingTool.FINGER))
        val stopped = collecting()
        stopped.close()
        assertEquals(HandwritingSignal.UNAVAILABLE, stopped.observe(3, challengeWord(3), pen))
    }

    @Test fun longerEnrollmentRejectsMismatchedSessionsAndNonAdjacentDuplicates() {
        for (count in listOf(0, 2, 6)) assertNull(FixedWordChallenge.enrollSequence(sequence(count)))
        val earlier = sequence(samples = 1..2)
        assertNull(FixedWordChallenge.enrollSequence(earlier, sequence(4, 3..4, 2)))
        assertNull(FixedWordChallenge.enrollSequence(earlier, sequence(5, 3..4, 2, owner = 11)))
        val later = sequence(5, 3..4, 2)
        val reversed = FixedWordChallenge.SequenceSession(10, 20, 2, pen, later.words.reversed())
        assertNull(FixedWordChallenge.enrollSequence(earlier, reversed))
        val words = sequence().words
        for (last in listOf(words.first(), FixedWordChallenge.Word(5, words.first().samples))) {
            val duplicate = FixedWordChallenge.SequenceSession(10, 20, 1, pen, words.take(4) + last)
            assertNull(FixedWordChallenge.enrollSequence(duplicate))
        }
    }
}
