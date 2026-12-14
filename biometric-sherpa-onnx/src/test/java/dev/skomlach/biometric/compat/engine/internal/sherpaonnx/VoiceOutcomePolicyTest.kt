package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceOutcomePolicyTest {
    @Test
    fun recorderFailureNeverContributesToBiometricLockout() {
        val decision = VoiceCaptureDecision(null, VoiceCaptureRejectReason.RECORDER_FAILURE,
            VoiceQualityIssue.NONE, false, false)
        assertFalse(shouldCountTowardsAutoCaptureLockout(decision))
        val policy = VoiceOutcomePolicy(maxSuspiciousCaptureAttempts = 1)
        assertEquals(VoiceOutcomeDecision.RecorderUnavailable, policy.onCaptureRejected(
            VoiceOutcomeProgress(0, 1000L), decision, 1100L))
    }

    @Test
    fun replayStillLocksOut() {
        val policy = VoiceOutcomePolicy(maxSuspiciousCaptureAttempts = 1)
        val rejection = VoiceCaptureDecision(null, VoiceCaptureRejectReason.QUALITY_ISSUE,
            VoiceQualityIssue.SAMPLE_REPLAY_RISK, false, true)
        assertTrue(policy.onCaptureRejected(VoiceOutcomeProgress(0, 1000L), rejection, 1100L)
            is VoiceOutcomeDecision.Lockout)
    }
}
