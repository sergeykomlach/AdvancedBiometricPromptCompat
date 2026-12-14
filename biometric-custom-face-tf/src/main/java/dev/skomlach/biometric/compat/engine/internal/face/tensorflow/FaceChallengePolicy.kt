package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import kotlin.math.abs
import kotlin.random.Random

internal enum class FaceChallengeAction {
    CENTER,
    LEFT,
    RIGHT
}

/** A completed challenge is reusable only for the same continuously matched identity. */
internal class FaceChallengeIdentityBinding {
    private var candidateId: String? = null

    fun reset() { candidateId = null }

    /** Returns true when existing challenge evidence must be discarded. */
    fun update(matchedCandidateId: String?): Boolean {
        val changed = candidateId != null && candidateId != matchedCandidateId
        candidateId = matchedCandidateId
        return changed
    }
}

internal enum class FaceChallengeDecision {
    IN_PROGRESS,
    COMPLETE,
    REJECTED
}

internal enum class FaceChallengeGuardDecision {
    ALLOW,
    TIMEOUT,
    ATTEMPTS_EXCEEDED
}

internal class FaceChallengeStepTimer {
    private var startedAtMs: Long? = null
    private var awaitingMatch = false
    private var turn: FaceChallengeAction? = null
    private var wrongTurnSinceMs: Long? = null
    var rejectedAttempts = 0
        private set

    fun clear() {
        startedAtMs = null
        awaitingMatch = false
        turn = null
        wrongTurnSinceMs = null
        rejectedAttempts = 0
    }

    fun deferUntilMatch() {
        clear()
        awaitingMatch = true
    }

    fun restart(nowMs: Long, previous: FaceChallengeAction? = null) {
        if (!awaitingMatch) startedAtMs = nowMs
        turn = previous
        wrongTurnSinceMs = null
        rejectedAttempts = 0
    }

    /** Only a sustained, distinct turn in the wrong direction consumes an attempt. */
    fun observeRejectedPose(expected: FaceChallengeAction, yaw: Float, target: Float, nowMs: Long) {
        if (!yaw.isFinite() || !target.isFinite() || target <= 0f) return
        if (abs(yaw) <= target / 3f) turn = null
        if (abs(yaw) < 2f * target / 3f) {
            wrongTurnSinceMs = null
            return
        }
        val current = if (yaw < 0f) FaceChallengeAction.LEFT else FaceChallengeAction.RIGHT
        if (current != turn) {
            turn = current
            wrongTurnSinceMs = nowMs.takeUnless { current == expected }
        }
        val since = wrongTurnSinceMs ?: return
        if (nowMs - since >= 350L) {
            rejectedAttempts++
            wrongTurnSinceMs = null
        }
    }

    fun onMatchingFrame(nowMs: Long): Long {
        awaitingMatch = false
        return startedAtMs ?: nowMs.also { startedAtMs = it }
    }
}

internal fun evaluateFaceChallengeGuard(
    stepStartedAtMs: Long,
    nowMs: Long,
    rejectedAttempts: Int,
    maxRejectedAttempts: Int,
    stepTimeoutMs: Long
): FaceChallengeGuardDecision {
    if (rejectedAttempts >= maxRejectedAttempts) {
        return FaceChallengeGuardDecision.ATTEMPTS_EXCEEDED
    }
    if (nowMs - stepStartedAtMs >= stepTimeoutMs) {
        return FaceChallengeGuardDecision.TIMEOUT
    }
    return FaceChallengeGuardDecision.ALLOW
}

internal inline fun faceSpoofFailureCode(isEnrolling: Boolean, recordAttempt: () -> Int?): Int {
    if (!isEnrolling) recordAttempt()?.let { return it }
    return dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED
}

internal fun generateFaceChallenge(
    sessionNonce: Long,
    length: Int
): List<FaceChallengeAction> {
    require(length >= 2) { "Face challenge must contain at least two actions" }
    val random = Random(sessionNonce)
    return buildList(length) {
        add(FaceChallengeAction.CENTER)
        repeat(length - 1) {
            val previous = last()
            add(FaceChallengeAction.entries.filterNot { it == previous }.random(random))
        }
    }
}

internal fun advanceFaceChallenge(
    expected: List<FaceChallengeAction>,
    index: Int,
    yawDegrees: Float,
    toleranceDegrees: Float,
    targetYawMagnitudeDegrees: Float = 15f
): FaceChallengeDecision {
    if (index !in expected.indices || !yawDegrees.isFinite() ||
        !toleranceDegrees.isFinite() || toleranceDegrees < 0f ||
        !targetYawMagnitudeDegrees.isFinite() || targetYawMagnitudeDegrees <= 0f
    ) {
        return FaceChallengeDecision.REJECTED
    }

    val targetYaw = when (expected[index]) {
        FaceChallengeAction.CENTER -> 0f
        FaceChallengeAction.LEFT -> -targetYawMagnitudeDegrees
        FaceChallengeAction.RIGHT -> targetYawMagnitudeDegrees
    }
    // Keep a gap between CENTER and either turn even for a small target or a wide tolerance.
    // A single stationary pose must never satisfy two different instructions.
    val tolerance = minOf(toleranceDegrees, targetYawMagnitudeDegrees / 3f)
    if (abs(yawDegrees - targetYaw) > tolerance) {
        return FaceChallengeDecision.REJECTED
    }
    return if (index == expected.lastIndex) {
        FaceChallengeDecision.COMPLETE
    } else {
        FaceChallengeDecision.IN_PROGRESS
    }
}
