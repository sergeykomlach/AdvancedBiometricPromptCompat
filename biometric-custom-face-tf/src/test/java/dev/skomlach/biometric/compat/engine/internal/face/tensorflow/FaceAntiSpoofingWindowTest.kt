package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Test

class FaceAntiSpoofingWindowTest {
    private fun policy(base: TensorFlowFaceConfig = TensorFlowFaceConfig()) =
        TfLiteBackendHelper.resolveEffectiveConfig(base, 29, 8) { false }

    @Test fun defaultSignInNeedsTwoMatchesBeforeFirstVoteAndFourActualVotes() {
        val config = policy()
        val window = FaceAntiSpoofingWindow(6, 4, 0.085f)
        for (score in listOf(0.01f, 0.15f)) {
            var state = FaceAuthenticationAttemptState()
            window.reset()
            for (frame in 1..5) {
                val attempt = evaluateFaceAuthenticationAttempt(state, "A", 0.2f, 0.98f, 3)
                state = attempt.state
                val stage = config.faceLivenessStep(attempt, frame)
                if (frame == 1) {
                    assertEquals(FaceLivenessStep.WARMUP, stage)
                    continue
                }
                assertEquals(FaceLivenessStep.EVALUATE, stage)
                val expected = when {
                    frame < 5 -> FaceAntiSpoofingDecision.PENDING
                    score < 0.085f -> FaceAntiSpoofingDecision.PASS
                    else -> FaceAntiSpoofingDecision.SPOOF
                }
                assertEquals(expected, window.add(score))
            }
        }
    }

    @Test fun newIdentityMustWarmUpEvenWhenTerminalAndStrideWouldSkipTheFrame() {
        val config = policy(TensorFlowFaceConfig(
            allowAdaptiveDeviceTuning = false, requiredConsecutiveMatches = 1,
            antiSpoofingFrameStride = 4, antiSpoofingWarmupMatches = 3
        ))
        var state = FaceAuthenticationAttemptState("A", 8)
        for (frame in 4..6) {
            val attempt = evaluateFaceAuthenticationAttempt(state, "B", 0.2f, 0.98f, 1)
            state = attempt.state
            assertEquals(FaceAuthenticationAttemptOutcome.SUCCESS, attempt.outcome)
            assertEquals(if (frame < 6) FaceLivenessStep.WARMUP else FaceLivenessStep.EVALUATE,
                config.faceLivenessStep(attempt, frame))
        }
    }

    @Test fun beforeRecognitionAndExplicitStrideKeepTheirSemantics() {
        val config = policy(TensorFlowFaceConfig(
            allowAdaptiveDeviceTuning = false, antiSpoofingFrameStride = 2,
            antiSpoofingWarmupMatches = 1
        ))
        val first = evaluateFaceAuthenticationAttempt(FaceAuthenticationAttemptState(), "A", 0.2f, 0.98f, 3)
        assertEquals(FaceLivenessStep.SKIP, config.faceLivenessStep(first, 1))
        assertEquals(FaceLivenessStep.EVALUATE, config.faceLivenessStep(first, 2))
        val before = config.copy(antiSpoofingMode = AntiSpoofingMode.BEFORE_RECOGNITION,
            antiSpoofingWarmupMatches = 5)
        assertEquals(FaceLivenessStep.EVALUATE, before.faceLivenessStep(first, 2))
        val terminal = first.copy(outcome = FaceAuthenticationAttemptOutcome.SUCCESS)
        assertEquals(FaceLivenessStep.EVALUATE, before.faceLivenessStep(terminal, 3))
        val retry = evaluateFaceAuthenticationAttempt(first.state, "A", 1.2f, 0.98f, 3)
        assertEquals(FaceLivenessStep.SKIP, config.faceLivenessStep(retry, 2))
    }

    @Test fun spoofTerminalFrameCannotReuseEarlierLiveEvidence() {
        val window = FaceAntiSpoofingWindow(5, 3, 0.28f)
        window.add(0.1f)
        window.add(0.1f)
        assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.8f))
    }

    @Test fun oneLiveFrameCannotAuthorizeASpoofDominatedWindow() {
        val window = FaceAntiSpoofingWindow(5, 3, 0.28f)
        window.add(0.8f)
        window.add(0.8f)
        assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.1f))
        assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.1f))
        assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.1f))
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.1f))
    }

    @Test fun strictWarmupCannotAuthorizeTheThirdMatchingFrame() {
        val window = FaceAntiSpoofingWindow(6, 4, 0.28f)
        repeat(3) { assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.1f)) }
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.1f))
    }

    @Test fun spoofWindowNeverBecomesALiveWindowDuringWarmup() {
        val window = FaceAntiSpoofingWindow(5, 3, 0.28f)
        repeat(2) { assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.8f)) }
        assertEquals(FaceAntiSpoofingDecision.SPOOF, window.add(0.8f))
    }

    @Test fun invalidInferenceDiscardsPreviousLiveEvidence() {
        for (invalid in listOf(null, Float.NaN, Float.POSITIVE_INFINITY, -0.1f, Float.MAX_VALUE)) {
            val window = FaceAntiSpoofingWindow(3, 2, 0.28f)
            window.add(0.1f)
            assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.1f))
            assertEquals(FaceAntiSpoofingDecision.UNAVAILABLE, window.add(invalid))
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.1f))
        }
    }

    @Test fun newSessionOrCandidateCannotReuseLiveEvidence() {
        val window = FaceAntiSpoofingWindow(3, 2, 0.28f)
        window.add(0.1f)
        window.add(0.1f)
        window.reset()
        assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.1f))
    }

    @Test fun pendingNeverPassesEvenInCompatibilityMode() {
        for (required in listOf(false, true)) {
            assertEquals(false, isFaceLivenessAccepted(FaceAntiSpoofingDecision.PENDING, required))
            assertEquals(false, isFaceLivenessAccepted(FaceAntiSpoofingDecision.SPOOF, required))
        }
        assertEquals(false, isFaceLivenessAccepted(FaceAntiSpoofingDecision.UNAVAILABLE, true))
        assertEquals(true, isFaceLivenessAccepted(FaceAntiSpoofingDecision.UNAVAILABLE, false))
        assertEquals(true, isFaceLivenessAccepted(FaceAntiSpoofingDecision.PASS, true))
    }

    @Test fun mixedGpuWindowNearMeanCutoffRequiresFreshCpuEvidence() {
        val window = FaceAntiSpoofingWindow(4, 3, 0.085f)
        for (score in listOf(0.05f, 0.05f, 0.1899f)) {
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(score, TfBackend.GPU))
        }
        val decision = window.add(0.05f, TfBackend.CPU)
        assertEquals(FaceAntiSpoofingDecision.RETRY_ON_CPU, decision)
        assertEquals(false, isFaceLivenessAccepted(decision, required = false))
        repeat(2) { assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.05f)) }
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.05f))
    }
}
