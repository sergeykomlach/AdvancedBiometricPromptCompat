package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.SoftwareBiometricAssurance
import kotlin.math.abs

internal fun isFaceAntiSpoofingAccepted(
    decision: SoftwareBiometricAssurance,
    requiredForAuthentication: Boolean
): Boolean {
    return when (decision) {
        SoftwareBiometricAssurance.PASS -> true
        SoftwareBiometricAssurance.SPOOF,
        SoftwareBiometricAssurance.MISMATCH,
        SoftwareBiometricAssurance.CAPTURE_UNTRUSTED -> false
        SoftwareBiometricAssurance.UNAVAILABLE -> !requiredForAuthentication
    }
}

internal fun classifyFaceAntiSpoofingScore(
    score: Float?,
    threshold: Float
): SoftwareBiometricAssurance {
    if (score == null || score !in 0f..1f || threshold !in 0f..1f) {
        return SoftwareBiometricAssurance.UNAVAILABLE
    }
    return if (score >= threshold) {
        SoftwareBiometricAssurance.SPOOF
    } else {
        SoftwareBiometricAssurance.PASS
    }
}

internal enum class FaceAntiSpoofingDecision { PENDING, PASS, SPOOF, UNAVAILABLE, RETRY_ON_CPU }

internal enum class FaceLivenessStep { SKIP, WARMUP, EVALUATE }

/** Sign-in only. A terminal match must wait for warmup and then always supply a current vote. */
internal fun EffectiveTensorFlowFaceConfig.faceLivenessStep(
    attempt: FaceAuthenticationAttempt,
    frameNumber: Int
): FaceLivenessStep = when {
    attempt.outcome == FaceAuthenticationAttemptOutcome.RETRY -> FaceLivenessStep.SKIP
    antiSpoofingMode == AntiSpoofingMode.AFTER_CANDIDATE &&
        attempt.state.consecutiveMatches < antiSpoofingWarmupMatches -> FaceLivenessStep.WARMUP
    attempt.outcome == FaceAuthenticationAttemptOutcome.SUCCESS ||
        frameNumber % antiSpoofingFrameStride == 0 -> FaceLivenessStep.EVALUATE
    else -> FaceLivenessStep.SKIP
}

internal fun isFaceLivenessAccepted(
    decision: FaceAntiSpoofingDecision,
    required: Boolean
): Boolean = decision == FaceAntiSpoofingDecision.PASS ||
    (decision == FaceAntiSpoofingDecision.UNAVAILABLE && !required)

/** Evidence belongs to one candidate in one capture session, never to the manager lifetime. */
internal class FaceAntiSpoofingWindow(
    private val windowSize: Int,
    private val minimumFrames: Int,
    private val threshold: Float
) {
    init {
        require(minimumFrames > 0 && windowSize >= minimumFrames)
        require(threshold.isFinite() && threshold in 0f..1f)
    }

    private val scores = ArrayDeque<FaceTfResult<Float>>()

    @Synchronized
    fun reset(): Boolean {
        val hadEvidence = scores.isNotEmpty()
        scores.clear()
        return hadEvidence
    }

    @Synchronized
    fun add(score: Float?, backend: TfBackend = TfBackend.CPU): FaceAntiSpoofingDecision {
        if (classifyFaceAntiSpoofingScore(score, threshold) == SoftwareBiometricAssurance.UNAVAILABLE) {
            reset()
            return FaceAntiSpoofingDecision.UNAVAILABLE
        }
        val validScore = requireNotNull(score)
        scores.addLast(FaceTfResult(validScore, backend))
        while (scores.size > windowSize) scores.removeFirst()
        if (scores.size < minimumFrames) return FaceAntiSpoofingDecision.PENDING
        val average = scores.sumOf { it.value.toDouble() } / scores.size
        val spoofVotes = scores.count { it.value >= threshold }
        val canDecideSpoof = validScore >= threshold && spoofVotes >= minimumFrames
        val canDecideLive = validScore < threshold && scores.size - spoofVotes >= minimumFrames
        if (canDecideSpoof || canDecideLive) {
            val gpuVotes = scores.count { it.backend == TfBackend.GPU }
            val meanError = MINI_FAS_NET_GPU_SCORE_TOLERANCE * gpuVotes / scores.size
            if (gpuVotes > 0 && abs(average - threshold) <= meanError) {
                reset()
                return FaceAntiSpoofingDecision.RETRY_ON_CPU
            }
        }
        return when {
            canDecideSpoof && average >= threshold -> FaceAntiSpoofingDecision.SPOOF
            canDecideLive && average < threshold -> FaceAntiSpoofingDecision.PASS
            else -> FaceAntiSpoofingDecision.PENDING
        }
    }
}
