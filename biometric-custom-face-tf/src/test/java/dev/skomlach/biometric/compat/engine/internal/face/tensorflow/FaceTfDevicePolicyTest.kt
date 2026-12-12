package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTfDevicePolicyTest {
    @Test
    fun eightCoreDeviceRejectedByLegacyGpuKeepsItsExistingAuthPolicy() {
        for (backend in TensorFlowBackendPreference.entries) {
            val config = TfLiteBackendHelper.resolveEffectiveConfig(
                TensorFlowFaceConfig(backendPreference = backend),
                sdk = 35,
                cores = 8,
                wasGpuDelegateSupported = { false }
            )
            assertEquals(DevicePerformanceClass.MID_RANGE, config.deviceClass)
            assertEquals(backend, config.recognitionBackendPreference)
            assertEquals(backend, config.antiSpoofingBackendPreference)
            assertEquals(1.0f, config.maxDistanceThreshold, 0f)
            assertEquals(2, config.requiredConsecutiveMatches)
            assertEquals(AntiSpoofingMode.AFTER_CANDIDATE, config.antiSpoofingMode)
            assertFalse(config.countFailedAttemptsForDistantMismatches)
            val attempt = evaluateFaceAuthenticationAttempt(
                state = FaceAuthenticationAttemptState("existing-profile", 1),
                candidateId = "existing-profile",
                distance = 0.99f,
                maximumDistance = config.maxDistanceThreshold,
                requiredConsecutiveMatches = config.requiredConsecutiveMatches
            )
            assertEquals(FaceAuthenticationAttemptOutcome.SUCCESS, attempt.outcome)
        }
    }

    @Test
    fun legacyHighEndDeviceKeepsItsStrictPolicyEvenWithCpuOnly() {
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
        assertEquals(AntiSpoofingMode.BEFORE_RECOGNITION, config.antiSpoofingMode)
        assertTrue(config.countFailedAttemptsForDistantMismatches)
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
