package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

class BehaviorVerdictTest {
    private val pen = HandwritingTool.STYLUS
    private val keys = BehaviorChannel.HARDWARE_KEYS

    private fun stroke(n: Int) = List(81) { i ->
        BehaviorPoint(i * 3f, (sin(i * PI / 15) * (44 + n * 0.1)).toFloat(),
            10L * i + i * n / 80, 0.5f + i / 500f)
    }

    private fun signature(n: Int) = BehaviorSample(
        BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), stroke(n)
    )

    private fun penTrace(n: Int, tilt: Float = 0.6f, azimuth: Float = 3.13f) =
        stroke(n).map { StylusPoint(it, tilt, azimuth) }

    @Test fun aSensorSuggestionNeedsMotionSupportAndAnIndependentDynamicMatch() {
        val low = BehaviorRiskLevel.LOW
        val uncertain = BehaviorRiskLevel.UNCERTAIN
        val high = BehaviorRiskLevel.ELEVATED
        assertTrue(StylusSignatureProfile.suggests(true, uncertain, low))
        assertFalse(StylusSignatureProfile.suggests(false, low, low))
        assertFalse(StylusSignatureProfile.suggests(true, high, low))
        assertFalse(StylusSignatureProfile.suggests(true, null, low))
        assertFalse(StylusSignatureProfile.suggests(true, low, null))
        assertFalse(StylusSignatureProfile.suggests(true, low, uncertain))
    }

    @Test fun stylusRiskRespectsCircularOrientationAndNeverOverridesOrdinaryVerification() {
        val refs = (1..3).map { penTrace(it) }
        val profile = requireNotNull(StylusSignatureProfile.enroll(refs))
        val control = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke)))
        for (n in 4..7) {
            val trace = when (n) {
                4 -> penTrace(n, azimuth = -3.13f)
                5 -> penTrace(n, tilt = 1.3f)
                6 -> penTrace(n, azimuth = 0.2f)
                else -> penTrace(n).map { StylusPoint(it.point.copy(pressure = it.point.pressure!! * 0.2f),
                    it.tiltRadians, it.azimuthRadians) }
            }
            val sample = signature(n).copy(strokePoints = trace.map { it.point })
            assertEquals(control.observe(sample, BehaviorChannel.STYLUS), profile.observe(trace))
            assertEquals(if (n == 4) BehaviorRiskLevel.LOW else BehaviorRiskLevel.ELEVATED, profile.sensorRisk)
        }
        assertNull(profile.observe(penTrace(4, azimuth = 1f)))
        assertNull(profile.sensorRisk)
        assertNull(profile.observe(penTrace(8)))
        control.close()
    }

    @Test fun failedStylusInferenceClosesTheSessionWithoutExposingTheException() {
        var calls = 0
        val registry = BehaviorModelRegistry()
        registry.install(BehaviorChannel.STYLUS, "78".repeat(32), 0.6f) {
            calls++
            throw IllegalArgumentException("private model failure")
        }
        val refs = (1..3).map { penTrace(it) }
        val profile = requireNotNull(StylusSignatureProfile.enroll(refs, registry))
        assertNull(profile.observe(penTrace(5)))
        assertNull(profile.sensorRisk)
        assertNull(profile.observe(penTrace(6)))
        assertEquals(1, calls)
    }

    @Test fun aSinglePointCannotEnrollOrKeepAStylusSessionOpen() {
        val refs = (1..3).map { penTrace(it) }
        val single = penTrace(4).take(1)
        assertNull(StylusSignatureProfile.enroll(refs.take(2) + listOf(single)))
        val profile = requireNotNull(StylusSignatureProfile.enroll(refs))
        assertNull(profile.observe(single))
        assertNull(profile.sensorRisk)
        assertNull(profile.observe(penTrace(5)))
    }

    @Test fun unavailableSensorsNeverBecomeZeroAndVerticalPensIgnoreAzimuth() {
        val refs = (1..3).map { penTrace(it, tilt = 0f) }
        val profile = requireNotNull(StylusSignatureProfile.enroll(refs))
        assertNotNull(profile.observe(penTrace(5, tilt = 0f, azimuth = 0f)))
        assertEquals(BehaviorRiskLevel.LOW, profile.sensorRisk)
        assertNull(profile.observe(penTrace(6, tilt = Float.NaN)))
        assertNull(profile.sensorRisk)
        for (invalid in listOf(penTrace(3, tilt = -1f), penTrace(3, azimuth = 4f),
            penTrace(3).map { StylusPoint(it.point.copy(pressure = null), 0f, 0f) },
            penTrace(3).map { StylusPoint(it.point.copy(pressure = 1f), 0f, 0f) })) {
            assertNull(StylusSignatureProfile.enroll(refs.take(2) + listOf(invalid)))
        }
    }

    private fun attempt(prompt: String, n: Int): BehaviorSample {
        val down = List(prompt.length) { it * 145L + it % 7 }
        return BehaviorSample(BehaviorMode.TYPING, prompt, down,
            down.mapIndexed { i, value -> value + 76 + n + i % 5 }, emptyList())
    }

    @Test fun partialSignalsDoNotRestoreTrustOrResetConsecutiveMismatches() {
        val risk = BehaviorRiskSession()
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, risk.observe(HandwritingSignal.RECHECK))
        repeat(11) {
            assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, risk.observe(HandwritingSignal.COLLECTING))
        }
        assertEquals(BehaviorVerdict.REJECTED, risk.observe(HandwritingSignal.RECHECK))
        assertNull(risk.observe(HandwritingSignal.CONSISTENT))
    }

    @Test fun positiveSignalClearsSuspicionButNotUnavailableOrChannelChanges() {
        val risk = BehaviorRiskSession()
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, risk.observe(ContinuousTypingSignal.READY))
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, risk.observe(ContinuousTypingSignal.BASELINE_READY))
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, risk.observe(ContinuousTypingSignal.RECHECK))
        assertEquals(BehaviorVerdict.RECOGNIZED, risk.observe(ContinuousTypingSignal.CONSISTENT))
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, risk.observe(ContinuousTypingSignal.RECHECK))
        assertNull(risk.observe(HandwritingSignal.CONSISTENT))
        assertNull(risk.observe(ContinuousTypingSignal.CONSISTENT))
        val ended = BehaviorRiskSession()
        assertNull(ended.observe(ContinuousTypingSignal.UNAVAILABLE))
        assertNull(ended.observe(ContinuousTypingSignal.CONSISTENT))
    }

    @Test fun trustedSessionsAreAtomicBoundedAndFrozenDuringVerification() {
        val profile = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke)))
        assertFalse(profile.addTrustedSession(HandwritingTool.FINGER, listOf(stroke(4))))
        assertFalse(profile.addTrustedSession(pen, listOf(stroke(4), stroke(1))))
        assertTrue(profile.addTrustedSession(pen, (4..6).map(::stroke)))
        assertFalse(profile.addTrustedSession(pen, listOf(stroke(5))))
        assertTrue(profile.addTrustedSession(pen, (7..12).map(::stroke)))
        assertFalse(profile.addTrustedSession(pen, listOf(stroke(13))))
        assertEquals(BehaviorVerdict.RECOGNIZED, profile.observe(signature(13), BehaviorChannel.STYLUS))
        assertNull(profile.observe(signature(13), BehaviorChannel.STYLUS))
        assertNull(profile.observe(signature(14), BehaviorChannel.STYLUS))
        val sealed = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke)))
        assertNull(sealed.observe(signature(2), BehaviorChannel.STYLUS))
        assertFalse(sealed.addTrustedSession(pen, listOf(stroke(4))))
    }

    @Test fun verificationCannotEnrollOrSwitchTool() {
        val profile = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke)))
        assertEquals(BehaviorVerdict.RECOGNIZED, profile.observe(signature(4), BehaviorChannel.STYLUS))
        assertFalse(profile.addTrustedSession(pen, listOf(stroke(5))))
        assertNull(profile.observe(signature(6), BehaviorChannel.FINGER))
        assertNull(profile.observe(signature(7), BehaviorChannel.STYLUS))
        assertNull(BehaviorChallenge.enrollSignature(pen, listOf(stroke(1), stroke(1), stroke(2))))
    }

    @Test fun independentTrialsKeepTheSameAcquisitionAndReplayChecksAsLiveProbes() {
        val profile = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke)))
        assertTrue(profile.addTrustedSession(pen, listOf(stroke(4))))
        assertNull(profile.study(signature(4)))
        val probe = signature(5)
        assertNull(profile.study(probe.copy(strokePoints = probe.strokePoints.take(8))))
        val expected = requireNotNull(profile.study(probe)).safeVerdict
        assertEquals(expected, profile.observe(probe, BehaviorChannel.STYLUS))
        profile.close()
    }

    @Test fun longPromptBindsContentSourceAndExactEventCount() {
        for (length in listOf(24, 25, 40, 41)) {
            val prompt = "a".repeat(length)
            val refs = (1..3).map { attempt(prompt, it) }
            val challenge = BehaviorChallenge.enrollPhrase(prompt, keys, refs)
            if (length !in 25..40) {
                assertNull(challenge)
                continue
            }
            val profile = requireNotNull(challenge)
            assertEquals(BehaviorVerdict.RECOGNIZED, profile.observe(attempt(prompt, 4), keys))
            assertNull(profile.observe(attempt("z".repeat(length), 5), keys))
            assertNull(profile.observe(attempt(prompt, 6), keys))
            val short = attempt(prompt.drop(1), 4).copy(phrase = prompt)
            assertNull(BehaviorChallenge.enrollPhrase(prompt, keys, refs.dropLast(1) + short))
            assertNull(BehaviorChallenge.enrollPhrase(prompt, BehaviorChannel.FINGER, refs))
            val other = requireNotNull(BehaviorChallenge.enrollPhrase(prompt, keys, refs))
            assertNull(other.observe(attempt(prompt, 4), BehaviorChannel.TOUCH_KEYS))
        }
    }

    @Test fun directionalDynamicsRespectTimeOriginAndPressure() {
        val sample = signature(1)
        val anchor = SignatureDynamics(sample)
        val later = sample.copy(strokePoints = sample.strokePoints.map { it.copy(timestampMs = it.timestampMs + 9_000_000_000) })
        assertEquals(0.0, anchor.cost(SignatureDynamics(later)), 1e-9)
        val force = sample.copy(strokePoints = sample.strokePoints.map { it.copy(pressure = it.pressure!! / 2) })
        assertTrue(anchor.cost(SignatureDynamics(force)) > 0.01)
    }

    @Test fun proposedRecoveryCannotGrantPositiveEvidence() {
        val suggested = BehaviorChallenge.Assessment(false, 0.7, 1.1)
        assertEquals(BehaviorVerdict.RECOGNIZED, suggested.verdict)
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, suggested.safeVerdict)
        assertEquals(BehaviorVerdict.REJECTED, BehaviorChallenge.Assessment(false, 0.5, 0.7).safeVerdict)
    }

    @Test fun imitationRiskDistinguishesSameOutlineWithUnfamiliarTimingWithoutLearningIt() {
        val profile = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke)))
        assertNull(profile.imitationRisk)
        val slowed = signature(4).copy(strokePoints = stroke(4).map { it.copy(timestampMs = it.timestampMs * 2) })
        assertNotNull(profile.observe(slowed, BehaviorChannel.STYLUS))
        assertEquals(BehaviorRiskLevel.ELEVATED, profile.imitationRisk)
        val probe = signature(5)
        assertEquals(BehaviorVerdict.RECOGNIZED, profile.observe(probe, BehaviorChannel.STYLUS))
        assertEquals(BehaviorRiskLevel.LOW, profile.imitationRisk)
        assertNull(profile.observe(probe, BehaviorChannel.STYLUS))
        assertNull(profile.imitationRisk)
    }

    @Test fun imitationRiskCatchesLocalHesitationAndSkipsAirTravel() {
        val refs = (1..3).map { n -> stroke(n).mapIndexed { i, p ->
            p.copy(strokeId = i / 41, pressure = null)
        } }
        val detector = SignatureImitationDetector(refs)
        val target = refs.last().mapIndexed { i, p ->
            p.copy(x = p.x + if (i >= 41) 500f else 0f, timestampMs = p.timestampMs + 9000)
        }
        assertEquals(BehaviorRiskLevel.LOW, detector.assess(target))
        val hesitant = target.mapIndexed { i, p -> p.copy(timestampMs = 9000L +
            if (i <= 40) 18L * i else 720L + (i - 40) * 2) }
        assertNotEquals(BehaviorRiskLevel.LOW, detector.assess(hesitant))
        assertEquals(BehaviorRiskLevel.UNCERTAIN, detector.assess(target.take(2)))
    }

    @Test fun diagnosticsCannotOverrideAModelVeto() {
        val registry = BehaviorModelRegistry()
        registry.install(BehaviorChannel.STYLUS, "78".repeat(32), 0.6f) { 0f }
        val profile = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke), registry))
        assertEquals(BehaviorVerdict.REJECTED, profile.observe(signature(5), BehaviorChannel.STYLUS))
        assertNull(profile.imitationRisk)
        assertFalse(profile.recoverySuggested)
        profile.close()
        val enhanced = requireNotNull(StylusSignatureProfile.enroll((1..3).map { penTrace(it) }, registry))
        enhanced.use {
            assertEquals(BehaviorVerdict.REJECTED, it.observe(penTrace(5)))
            assertNull(it.sensorRisk)
            assertFalse(it.recoverySuggested)
        }
    }

    @Test fun swappingFastAndSlowHalvesPreservesGlobalHistogramButIsNotLowRisk() {
        fun trace(fastFirst: Boolean): List<BehaviorPoint> {
            var time = 0L
            return List(81) { i ->
                if (i > 0) time += if ((i <= 40) == fastFirst) 6L else 14L
                BehaviorPoint(i.toFloat(), (i % 10).toFloat(), time)
            }
        }
        val original = trace(true)
        val detector = SignatureImitationDetector(List(3) { original })
        assertEquals(BehaviorRiskLevel.LOW, detector.assess(original))
        assertNotEquals(BehaviorRiskLevel.LOW, detector.assess(trace(false)))
    }

    @Test fun oneDissentingAnchorBlocksLowRiskWithoutAloneIndicatingForgery() {
        val slow = stroke(3).map { it.copy(timestampMs = 2 * it.timestampMs) }
        val detector = SignatureImitationDetector(listOf(stroke(1), slow, stroke(2)))
        assertEquals(BehaviorRiskLevel.UNCERTAIN, detector.assess(stroke(4)))
        assertEquals(BehaviorRiskLevel.ELEVATED, detector.assess(slow))
    }

    @Test fun closeDuringModelVetoDoesNotWaitOrDeliverALateMatch() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val registry = BehaviorModelRegistry()
        registry.install(BehaviorChannel.STYLUS, "34".repeat(32), 0.5f) {
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            1f
        }
        val profile = requireNotNull(BehaviorChallenge.enrollSignature(pen, (1..3).map(::stroke), registry))
        assertFalse(profile.addTrustedSession(pen, listOf(stroke(4))))
        val verification = FutureTask { profile.observe(signature(5), BehaviorChannel.STYLUS) }
        Thread(verification).start()
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val stop = FutureTask { profile.close() }
            Thread(stop).start()
            stop.get(2, TimeUnit.SECONDS)
        } finally {
            release.countDown()
        }
        assertNull(verification.get(5, TimeUnit.SECONDS))
        assertFalse(profile.recoverySuggested)
    }

    @Test fun modelBoundAndCombinedRequireEveryCheckAndKeepTheBooleanContract() {
        val models = BehaviorModelRegistry()
        val source = BehaviorSource.HARDWARE_STYLUS
        fun combined(n: Int) = attempt("abcdefghij", n).copy(
            mode = BehaviorMode.COMBINED, strokePoints = stroke(n)
        )
        val refs = (1..3).map(::combined)
        val probe = combined(4)
        assertTrue(models.verify(null, source, refs, probe))
        val wrongPrompt = probe.copy(phrase = "xxxxxxxxxx")
        assertEquals(BehaviorVerdict.INSUFFICIENT_DATA, models.assess(null, source, refs, wrongPrompt))
        assertFalse(models.verify(null, source, refs, wrongPrompt))
        models.install(keys, "01".repeat(32), 0.5f) { 1f }
        var calls = 0
        models.install(BehaviorChannel.STYLUS, "02".repeat(32), 0.5f) { calls++; 0f }
        val bound = requireNotNull(models.policy(source, refs.first()))
        assertEquals(BehaviorVerdict.REJECTED, models.assess(bound, source, refs, probe))
        assertFalse(models.verify(bound, source, refs, probe))
        assertEquals(2, calls)
        assertTrue(models.verify(null, source, refs, probe))
    }
}
