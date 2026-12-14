package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTfDevicePolicyTest {
    @Test
    fun gpuEligibilityAndCoreCountDoNotChangeTheAuthenticationPolicy() {
        for (backend in TensorFlowBackendPreference.entries) {
            for (profile in TensorFlowPerformanceProfile.entries) {
                val base = TensorFlowFaceConfig(backendPreference = backend, performanceProfile = profile)
                val high = TfLiteBackendHelper.resolveEffectiveConfig(base, 35, 8) { true }
                val mid = TfLiteBackendHelper.resolveEffectiveConfig(base, 35, 8) { false }
                val low = TfLiteBackendHelper.resolveEffectiveConfig(base, 24, 2) { false }
                assertEquals(DevicePerformanceClass.HIGH_END, high.deviceClass)
                assertEquals(high.copy(deviceClass = DevicePerformanceClass.MID_RANGE), mid)
                assertEquals(high.copy(deviceClass = DevicePerformanceClass.LOW_END), low)
                assertEquals(backend, high.recognitionBackendPreference)
                assertEquals(backend, high.antiSpoofingBackendPreference)
            }
        }
    }

    @Test
    fun defaultPolicyKeepsTheStrongerMatchAndLivenessRequirementsOnCpu() {
        val config = TfLiteBackendHelper.resolveEffectiveConfig(
            TensorFlowFaceConfig(backendPreference = TensorFlowBackendPreference.CPU_ONLY),
            sdk = 28,
            cores = 8,
            wasGpuDelegateSupported = { true }
        )
        assertEquals(DevicePerformanceClass.HIGH_END, config.deviceClass)
        assertEquals(TensorFlowBackendPreference.CPU_ONLY, config.recognitionBackendPreference)
        assertEquals(0.98f, config.maxDistanceThreshold, 0f)
        assertEquals(3, config.requiredConsecutiveMatches)
        assertEquals(AntiSpoofingMode.AFTER_CANDIDATE, config.antiSpoofingMode)
        assertTrue(config.countFailedAttemptsForDistantMismatches)
        assertEquals(0.085f, config.antiSpoofingScoreThreshold, 0f)
        assertEquals(1, config.antiSpoofingFrameStride)
        assertEquals(6, config.antiSpoofingWindowSize)
        assertEquals(4, config.antiSpoofingMinFramesToDecide)
        fun outcome(distance: Float) = evaluateFaceAuthenticationAttempt(
            FaceAuthenticationAttemptState("existing-profile", 2), "existing-profile", distance,
            config.maxDistanceThreshold, config.requiredConsecutiveMatches
        ).outcome
        assertEquals(FaceAuthenticationAttemptOutcome.RETRY, outcome(0.99f))
        assertEquals(FaceAuthenticationAttemptOutcome.SUCCESS, outcome(0.97f))
        val window = FaceAntiSpoofingWindow(config.antiSpoofingWindowSize,
            config.antiSpoofingMinFramesToDecide, config.antiSpoofingScoreThreshold)
        repeat(3) { assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.04f)) }
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.04f))
    }

    @Test
    fun fastAndLowEndCannotRelaxExplicitThresholdsOrDisableEnrollmentPad() {
        val base = TensorFlowFaceConfig(
            performanceProfile = TensorFlowPerformanceProfile.FAST,
            maxDistanceThresholds = 0.8f, requiredConsecutiveMatches = 5,
            antiSpoofingMode = AntiSpoofingMode.BEFORE_RECOGNITION,
            antiSpoofingOnAuthentication = false, antiSpoofingOnEnrollment = true,
            antiSpoofingScoreThreshold = 0.04f, antiSpoofingWindowSize = 8,
            antiSpoofingMinFramesToDecide = 6, antiSpoofingFrameStride = 1,
            maxHeadAngleX = 8f, maxHeadAngleY = 9f
        )
        for (adaptive in listOf(false, true)) {
            val config = TfLiteBackendHelper.resolveEffectiveConfig(
                base.copy(allowAdaptiveDeviceTuning = adaptive), 24, 2
            ) { false }
            assertTrue(config.maxDistanceThreshold <= 0.8f)
            assertEquals(5, config.requiredConsecutiveMatches)
            assertEquals(8f, config.maxHeadAngleX, 0f)
            assertEquals(9f, config.maxHeadAngleY, 0f)
            assertEquals(AntiSpoofingMode.BEFORE_RECOGNITION, config.antiSpoofingMode)
            assertTrue(config.antiSpoofingOnEnrollment)
            assertFalse(config.antiSpoofingOnAuthentication)
            assertTrue(config.antiSpoofingEnabled)
            assertEquals(0.04f, config.antiSpoofingScoreThreshold, 0f)
            assertEquals(6, config.antiSpoofingMinFramesToDecide)
            assertEquals(1, config.antiSpoofingFrameStride)
            val cpu = TfBackendSelection(TfBackend.CPU, 1, "test")
            assertTrue(TfLiteBackendHelper.evaluateRationality(cpu, "FaceAntiSpoofing", config).antiSpoofingAllowed)
            assertFalse(TfLiteBackendHelper.evaluateRationality(cpu, "FaceAntiSpoofing",
                config.copy(antiSpoofingEnabled = false)).antiSpoofingAllowed)
        }
    }

    @Test
    fun uniformPolicyPreservesUnanimousVotingAndTheChallengeTurn() {
        val base = TensorFlowFaceConfig(
            antiSpoofingWindowSize = 4, antiSpoofingMinFramesToDecide = 4,
            faceChallengeEnabled = true, maxHeadAngleY = 1f
        )
        val config = TfLiteBackendHelper.resolveEffectiveConfig(base, 35, 8) { true }
        assertEquals(10f, config.maxHeadAngleY, 0f)
        val window = FaceAntiSpoofingWindow(
            config.antiSpoofingWindowSize, config.antiSpoofingMinFramesToDecide, config.antiSpoofingScoreThreshold
        )
        repeat(2) { window.add(0.01f) }
        window.add(0.1f)
        repeat(3) { assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(0.01f)) }
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(0.01f))
    }

    @Test
    fun strictPolicyTightensBothScoresAndDoesNotOverflowQualityLimits() {
        val base = TensorFlowFaceConfig(
            performanceProfile = TensorFlowPerformanceProfile.STRICT,
            minLaplacianScore = Int.MAX_VALUE, minFaceSizePx = Int.MAX_VALUE, minBrightnessLuma = 255
        )
        val config = TfLiteBackendHelper.resolveEffectiveConfig(base, 24, 2) { false }
        assertEquals(0.96f, config.maxDistanceThreshold, 1e-6f)
        assertEquals(0.065f, config.antiSpoofingScoreThreshold, 1e-6f)
        assertEquals(Int.MAX_VALUE, config.minLaplacianScore)
        assertEquals(Int.MAX_VALUE, config.minFaceSizePx)
        assertEquals(255, config.minBrightnessLuma)
        assertEquals(2_500L, config.errorCooldownMs)
        assertThrows(IllegalArgumentException::class.java) { base.copy(antiSpoofingMinFramesToDecide = 0) }
    }

    @Test
    fun explicitClassAndIneligibleHardwareDoNotProbeTheGpu() {
        val probe = { error("A GPU probe is unnecessary") }
        val base = TensorFlowFaceConfig()
        assertEquals(DevicePerformanceClass.MID_RANGE,
            TfLiteBackendHelper.resolveEffectiveConfig(base, 27, 8, probe).deviceClass)
        assertEquals(DevicePerformanceClass.MID_RANGE,
            TfLiteBackendHelper.resolveEffectiveConfig(base, 35, 7, probe).deviceClass)
        assertEquals(DevicePerformanceClass.LOW_END,
            TfLiteBackendHelper.resolveEffectiveConfig(base, 35, 3, probe).deviceClass)
        assertEquals(DevicePerformanceClass.HIGH_END, TfLiteBackendHelper.resolveEffectiveConfig(
            base.copy(forceDeviceClass = DevicePerformanceClass.HIGH_END), 27, 4, probe
        ).deviceClass)
    }
}
