package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Test

class FaceChallengeGuardPolicyTest {
    @Test
    fun `capture gap gives the next matching frame a fresh step deadline`() {
        val timer = FaceChallengeStepTimer()
        timer.restart(100L)
        assertEquals(100L, timer.onMatchingFrame(500L))

        timer.deferUntilMatch()
        timer.restart(1_000L)
        timer.restart(2_000L) // An unusable frame can reset the challenge before it reacquires a match.
        val matchTime = 8_000L
        assertEquals(matchTime, timer.onMatchingFrame(matchTime))
        assertEquals(matchTime, timer.onMatchingFrame(9_000L))
        assertEquals(
            FaceChallengeGuardDecision.TIMEOUT,
            evaluateFaceChallengeGuard(timer.onMatchingFrame(13_000L), 13_000L, 0, 3, 5_000L)
        )

        timer.restart(14_000L)
        assertEquals(14_000L, timer.onMatchingFrame(15_000L))
    }

    @Test
    fun `active step remains valid before timeout`() {
        assertEquals(
            FaceChallengeGuardDecision.ALLOW,
            evaluateFaceChallengeGuard(
                stepStartedAtMs = 1_000L,
                nowMs = 3_000L,
                rejectedAttempts = 0,
                maxRejectedAttempts = 3,
                stepTimeoutMs = 5_000L
            )
        )
    }

    @Test
    fun `expired step is rejected`() {
        assertEquals(
            FaceChallengeGuardDecision.TIMEOUT,
            evaluateFaceChallengeGuard(1_000L, 6_001L, 0, 3, 5_000L)
        )
    }

    @Test
    fun `too many rejected attempts are bounded`() {
        assertEquals(
            FaceChallengeGuardDecision.ATTEMPTS_EXCEEDED,
            evaluateFaceChallengeGuard(1_000L, 2_000L, 3, 3, 5_000L)
        )
    }
}
