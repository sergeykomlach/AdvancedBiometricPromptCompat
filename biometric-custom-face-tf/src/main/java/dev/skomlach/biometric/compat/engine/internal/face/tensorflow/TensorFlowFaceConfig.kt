/*
 *  Copyright (c) 2025 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import androidx.annotation.FloatRange
import androidx.annotation.IntRange

/**
 * Public configuration for TensorFlow face recognition / anti-spoofing pipeline.
 *
 * Most callers should only need [performanceProfile] and perhaps [maxDistanceThresholds].
 *
 * Advanced users may override individual thresholds and backend policy.
 */
enum class TensorFlowPerformanceProfile {
    FAST,
    BALANCED,
    STRICT,
    AUTO
}

enum class TensorFlowBackendPreference {
    AUTO,
    CPU_ONLY,
    GPU_PREFERRED,
    GPU_ONLY
}

enum class AntiSpoofingMode {
    OFF,
    AUTO,
    BEFORE_RECOGNITION,
    AFTER_CANDIDATE
}

enum class DevicePerformanceClass {
    LOW_END,
    MID_RANGE,
    HIGH_END
}

data class TensorFlowFaceConfig(
    // Unit-normalized distance of 1 is cosine similarity 0.50 for Intel 0095.
    @FloatRange(from = 0.5, to = 1.0)
    val maxDistanceThresholds: Float = 1.0f,
    @IntRange(from = 1)
    val requiredConsecutiveMatches: Int = 2,
    val performanceProfile: TensorFlowPerformanceProfile = TensorFlowPerformanceProfile.AUTO,
    // AUTO learns from complete recognition/liveness pairs. CPU_ONLY skips GPU preparation.
    val backendPreference: TensorFlowBackendPreference = TensorFlowBackendPreference.AUTO,
    val antiSpoofingMode: AntiSpoofingMode = AntiSpoofingMode.AUTO,
    // Together these flags enable the former high-end policy across all device classes.
    val allowAdaptiveDeviceTuning: Boolean = true,
    val strictPolicyOnModernDevices: Boolean = true,
    // Retained for compatibility. A slower device no longer reduces authentication requirements.
    val relaxedPolicyOnLowEndDevices: Boolean = true,
    @FloatRange(from = 0.0, to = 45.0)
    val maxHeadAngleX: Float = 22f,
    @FloatRange(from = 0.0, to = 45.0)
    val maxHeadAngleY: Float = 22f,
    val faceChallengeEnabled: Boolean = false,
    val requireRealCameraProviderForAuthentication: Boolean = true,
    @IntRange(from = 2, to = 4)
    val faceChallengeLength: Int = 2,
    @FloatRange(from = 1.0, to = 20.0)
    val faceChallengeYawDegrees: Float = 12f,
    @FloatRange(from = 0.0, to = 10.0)
    val faceChallengeToleranceDegrees: Float = 6f,
    @IntRange(from = 500, to = 30_000)
    val faceChallengeStepTimeoutMs: Long = 5_000L,
    @IntRange(from = 1, to = 10)
    val faceChallengeMaxRejectedAttempts: Int = 3,
    @IntRange(from = 64)
    val minFaceSizePx: Int = 150,
    @IntRange(from = 0, to = 255)
    val minBrightnessLuma: Int = 48,
    @IntRange(from = 0)
    val minLaplacianScore: Int = FaceAntiSpoofing.LAPLACIAN_THRESHOLD,
    // Kept for configuration compatibility. Intel recognition uses a fixed five-point alignment.
    @FloatRange(from = 1.0, to = 2.5)
    val recognitionCropScale: Float = 1.30f,
    // Margin around the square used for brightness and sharpness checks.
    @FloatRange(from = 1.0, to = 3.0)
    val livenessCropScale: Float = 1.0f,
    val antiSpoofingEnabled: Boolean = true,
    // Explicit false is a compatibility opt-out, not equivalent biometric assurance.
    val requireAntiSpoofingForAuthentication: Boolean = true,
    // Lower values tighten the MiniFASNetV2 gate. Larger legacy values are capped at 0.085.
    @FloatRange(from = 0.0, to = 1.0)
    val antiSpoofingScoreThreshold: Float = MINI_FAS_NET_MAX_SPOOF_SCORE,
    @IntRange(from = 1)
    val antiSpoofingWindowSize: Int = 5,
    @IntRange(from = 1)
    val antiSpoofingMinFramesToDecide: Int = 3,
    @IntRange(from = 1)
    val antiSpoofingFrameStride: Int = 2,
    // AFTER_CANDIDATE counts consecutive matches of one identity, including the current frame.
    @IntRange(from = 1)
    val antiSpoofingWarmupMatches: Int = 1,
    val antiSpoofingOnEnrollment: Boolean = true,
    val antiSpoofingOnAuthentication: Boolean = true,
    @IntRange(from = 0)
    val errorCooldownMs: Long = 2_000L,
    @IntRange(from = 1)
    val maxFailedAttemptsBeforeLockout: Int = 5,
    @IntRange(from = 1)
    val maxTemporaryLockoutsBeforePermanent: Int = 5,
    @IntRange(from = 1)
    val lockoutDurationMs: Long = 30_000L,
    val countFailedAttemptsForDistantMismatches: Boolean = false,
    @FloatRange(from = 0.0, to = 0.5)
    val mismatchGraceDistanceDelta: Float = 0.08f,
    val recognitionCpuThreads: Int? = 4,
    val antiSpoofingCpuThreads: Int? = 2,
    val forceDeviceClass: DevicePerformanceClass? = null
) {
    init {
        require(maxDistanceThresholds in 0.5f..1.0f) {
            "maxDistanceThresholds must be between 0.5 and 1.0, but was $maxDistanceThresholds"
        }
        require(requiredConsecutiveMatches > 0) {
            "requiredConsecutiveMatches must be positive, but was $requiredConsecutiveMatches"
        }
        require(maxHeadAngleX in 0f..45f) { "maxHeadAngleX must be in 0..45" }
        require(maxHeadAngleY in 0f..45f) { "maxHeadAngleY must be in 0..45" }
        require(faceChallengeLength in 2..4) {
            "faceChallengeLength must be between 2 and 4"
        }
        require(faceChallengeYawDegrees in 1f..20f) {
            "faceChallengeYawDegrees must be between 1 and 20"
        }
        require(faceChallengeToleranceDegrees in 0f..10f) {
            "faceChallengeToleranceDegrees must be between 0 and 10"
        }
        require(faceChallengeStepTimeoutMs in 500L..30_000L) {
            "faceChallengeStepTimeoutMs must be between 500 and 30000"
        }
        require(faceChallengeMaxRejectedAttempts in 1..10) {
            "faceChallengeMaxRejectedAttempts must be between 1 and 10"
        }
        require(minFaceSizePx >= 64) { "minFaceSizePx must be >= 64" }
        require(minBrightnessLuma in 0..255) { "minBrightnessLuma must be in 0..255" }
        require(minLaplacianScore >= 0) { "minLaplacianScore must be >= 0" }
        require(recognitionCropScale >= 1f) { "recognitionCropScale must be >= 1.0" }
        require(livenessCropScale >= 1f) { "livenessCropScale must be >= 1.0" }
        require(antiSpoofingScoreThreshold in 0f..1f) {
            "antiSpoofingScoreThreshold must be in 0..1"
        }
        require(antiSpoofingMinFramesToDecide > 0) { "antiSpoofingMinFramesToDecide must be > 0" }
        require(antiSpoofingWindowSize >= antiSpoofingMinFramesToDecide) {
            "antiSpoofingWindowSize must be >= antiSpoofingMinFramesToDecide"
        }
        require(antiSpoofingFrameStride > 0) { "antiSpoofingFrameStride must be > 0" }
        require(antiSpoofingWarmupMatches > 0) { "antiSpoofingWarmupMatches must be > 0" }

        require(errorCooldownMs >= 0) { "errorCooldownMs must be >= 0" }
        require(maxFailedAttemptsBeforeLockout > 0) { "maxFailedAttemptsBeforeLockout must be > 0" }
        require(maxTemporaryLockoutsBeforePermanent > 0) {
            "maxTemporaryLockoutsBeforePermanent must be > 0"
        }
        require(lockoutDurationMs > 0) { "lockoutDurationMs must be > 0" }
        require(mismatchGraceDistanceDelta in 0f..0.5f) {
            "mismatchGraceDistanceDelta must be in 0..0.5"
        }
        recognitionCpuThreads?.let { require(it > 0) { "recognitionCpuThreads must be > 0" } }
        antiSpoofingCpuThreads?.let { require(it > 0) { "antiSpoofingCpuThreads must be > 0" } }
    }
}
