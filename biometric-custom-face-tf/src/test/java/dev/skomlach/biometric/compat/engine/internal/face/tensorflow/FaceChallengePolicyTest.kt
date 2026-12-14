package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Test

class FaceChallengePolicyTest {
    @Test fun everyStepRequiresMovementEvenForLongChallenges() {
        for (nonce in 0L..100L) {
            val challenge = generateFaceChallenge(nonce, 4)
            assertEquals(4, challenge.size)
            assertEquals(false, challenge.zipWithNext().any { (a, b) -> a == b })
        }
    }

    @Test fun waitingAndTransitionFramesDoNotConsumeAttemptsAtAnyFrameRate() {
        for (interval in listOf(16L, 40L, 100L, 200L)) {
            val timer = FaceChallengeStepTimer()
            timer.restart(0L)
            for (time in 0L..1_800L step interval) {
                timer.observeRejectedPose(FaceChallengeAction.LEFT, if (time < 1_000L) 0f else -7f, 12f, time)
            }
            assertEquals(0, timer.rejectedAttempts)
            for (time in 2_000L..3_200L step interval) {
                timer.observeRejectedPose(FaceChallengeAction.LEFT, 12f, 12f, time)
            }
            assertEquals(1, timer.rejectedAttempts)
            timer.observeRejectedPose(FaceChallengeAction.LEFT, 0f, 12f, 3_500L)
            timer.observeRejectedPose(FaceChallengeAction.LEFT, 12f, 12f, 3_600L)
            timer.observeRejectedPose(FaceChallengeAction.LEFT, 12f, 12f, 4_000L)
            assertEquals(2, timer.rejectedAttempts)
            timer.restart(4_100L, previous = FaceChallengeAction.RIGHT)
            timer.observeRejectedPose(FaceChallengeAction.LEFT, 12f, 12f, 4_150L)
            timer.observeRejectedPose(FaceChallengeAction.LEFT, 12f, 12f, 4_600L)
            assertEquals(0, timer.rejectedAttempts)
        }
    }

    @Test
    fun `same session nonce produces the same challenge sequence`() {
        val first = generateFaceChallenge(sessionNonce = 42L, length = 3)
        val second = generateFaceChallenge(sessionNonce = 42L, length = 3)

        assertEquals(first, second)
    }

    @Test
    fun `challenge sequence starts centered and has requested length`() {
        val challenge = generateFaceChallenge(sessionNonce = 42L, length = 4)

        assertEquals(4, challenge.size)
        assertEquals(FaceChallengeAction.CENTER, challenge.first())
    }

    @Test
    fun `a stationary face cannot satisfy both center and a turn`() {
        for (direction in listOf(FaceChallengeAction.LEFT, FaceChallengeAction.RIGHT)) {
            val challenge = listOf(FaceChallengeAction.CENTER, direction)
            val sign = if (direction == FaceChallengeAction.LEFT) -1f else 1f
            for ((target, tolerance) in listOf(12f to 6f, 10f to 6f, 4f to 6f, 1f to 10f)) {
                for (step in -100..100) {
                    val yaw = target * step / 100f
                    if (advanceFaceChallenge(challenge, 0, yaw, tolerance, target) == FaceChallengeDecision.IN_PROGRESS) {
                        assertEquals(FaceChallengeDecision.REJECTED,
                            advanceFaceChallenge(challenge, 1, yaw, tolerance, target))
                    }
                }
                assertEquals(FaceChallengeDecision.IN_PROGRESS,
                    advanceFaceChallenge(challenge, 0, 0f, tolerance, target))
                assertEquals(FaceChallengeDecision.COMPLETE,
                    advanceFaceChallenge(challenge, 1, sign * target, tolerance, target))
            }
        }
    }

    @Test
    fun `valid sequence completes`() {
        val challenge = listOf(FaceChallengeAction.CENTER, FaceChallengeAction.LEFT)

        assertEquals(
            FaceChallengeDecision.IN_PROGRESS,
            advanceFaceChallenge(challenge, 0, yawDegrees = 0f, toleranceDegrees = 6f)
        )
        assertEquals(
            FaceChallengeDecision.COMPLETE,
            advanceFaceChallenge(challenge, 1, yawDegrees = -15f, toleranceDegrees = 6f)
        )
    }

    @Test
    fun `incomplete sequence does not authenticate`() {
        assertEquals(
            FaceChallengeDecision.IN_PROGRESS,
            advanceFaceChallenge(
                expected = listOf(FaceChallengeAction.CENTER, FaceChallengeAction.RIGHT),
                index = 0,
                yawDegrees = 0f,
                toleranceDegrees = 6f
            )
        )
    }

    @Test
    fun `wrong action rejects the sequence`() {
        assertEquals(
            FaceChallengeDecision.REJECTED,
            advanceFaceChallenge(
                expected = listOf(FaceChallengeAction.LEFT),
                index = 0,
                yawDegrees = 15f,
                toleranceDegrees = 6f
            )
        )
    }

    @Test
    fun `replayed action after completion is rejected`() {
        assertEquals(
            FaceChallengeDecision.REJECTED,
            advanceFaceChallenge(
                expected = listOf(FaceChallengeAction.CENTER),
                index = 1,
                yawDegrees = 0f,
                toleranceDegrees = 6f
            )
        )
    }
}
