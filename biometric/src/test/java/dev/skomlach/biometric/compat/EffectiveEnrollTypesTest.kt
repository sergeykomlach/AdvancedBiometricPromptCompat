package dev.skomlach.biometric.compat

import org.junit.Assert.assertEquals
import org.junit.Test

class EffectiveEnrollTypesTest {

    @Test
    fun legacySoftwareFaceEnrollmentKeepsItsTargetWhenSystemFaceIsAvailable() {
        val systemFace = SelectedBiometricRoute(
            type = BiometricType.BIOMETRIC_FACE,
            provider = BiometricProviderType.HARDWARE,
            usesBiometricPromptHardware = true,
            permissions = emptyList()
        )
        val softwareFace = systemFace.copy(
            provider = BiometricProviderType.SOFTWARE,
            usesBiometricPromptHardware = false
        )
        val route = pickSelectedBiometricRoute(
            requestApi = BiometricApi.LEGACY_API,
            preferSystemFaceHardware = true,
            preferHighPrioritySoftware = false,
            biometricPromptRoute = systemFace,
            legacyHardwareRoute = null,
            fallbackRoute = softwareFace,
            requestType = BiometricType.BIOMETRIC_FACE
        )
        val effectiveTypes = resolveEffectiveEnrollTypes(
            types = listOf(BiometricType.BIOMETRIC_FACE),
            hasSystemHardware = { true },
            keepSystemType = { shouldKeepSystemEnrollType(route) },
            isActive = { true }
        )

        assertEquals(softwareFace, route)
        assertEquals(listOf(BiometricType.BIOMETRIC_FACE), effectiveTypes)
        assertEquals(
            BiometricSetupContinuation.ENROLL_SOFTWARE,
            resolveBiometricSetupContinuation(
                hardwareEnrollmentStillRequired = false,
                hasSoftwareEnrollmentTargets = effectiveTypes.isNotEmpty() &&
                    route?.provider == BiometricProviderType.SOFTWARE,
                hardwareEnrolledThisRun = false
            )
        )
    }

    @Test
    fun keepingSelectedSoftwareRouteDoesNotBypassItsUnavailableEnrollmentState() {
        val softwareFace = SelectedBiometricRoute(
            type = BiometricType.BIOMETRIC_FACE,
            provider = BiometricProviderType.SOFTWARE,
            usesBiometricPromptHardware = false,
            permissions = emptyList()
        )
        val effectiveTypes = resolveEffectiveEnrollTypes(
            types = listOf(BiometricType.BIOMETRIC_FACE),
            hasSystemHardware = { true },
            keepSystemType = { shouldKeepSystemEnrollType(softwareFace) },
            isActive = { false }
        )

        assertEquals(emptyList<BiometricType>(), effectiveTypes)
    }

    @Test
    fun `filters out types that already have system hardware during enroll`() {
        val effectiveTypes = resolveEffectiveEnrollTypes(
            types = listOf(
                BiometricType.BIOMETRIC_FINGERPRINT,
                BiometricType.BIOMETRIC_FACE
            ),
            hasSystemHardware = { type -> type == BiometricType.BIOMETRIC_FINGERPRINT },
            keepSystemType = { false },
            isActive = { true }
        )

        assertEquals(listOf(BiometricType.BIOMETRIC_FACE), effectiveTypes)
    }

    @Test
    fun `keeps only active non system hardware types during enroll`() {
        val effectiveTypes = resolveEffectiveEnrollTypes(
            types = listOf(
                BiometricType.BIOMETRIC_FINGERPRINT,
                BiometricType.BIOMETRIC_FACE,
                BiometricType.BIOMETRIC_IRIS
            ),
            hasSystemHardware = { type -> type == BiometricType.BIOMETRIC_FINGERPRINT },
            keepSystemType = { false },
            isActive = { type -> type == BiometricType.BIOMETRIC_FACE }
        )

        assertEquals(listOf(BiometricType.BIOMETRIC_FACE), effectiveTypes)
    }

    @Test
    fun `keeps system hardware face during enroll when selected route stays on hardware`() {
        val hardwareRoute = SelectedBiometricRoute(
            type = BiometricType.BIOMETRIC_FACE,
            provider = BiometricProviderType.HARDWARE,
            usesBiometricPromptHardware = true,
            permissions = emptyList()
        )
        val effectiveTypes = resolveEffectiveEnrollTypes(
            types = listOf(
                BiometricType.BIOMETRIC_FACE
            ),
            hasSystemHardware = { type -> type == BiometricType.BIOMETRIC_FACE },
            keepSystemType = { type ->
                type == BiometricType.BIOMETRIC_FACE &&
                        shouldKeepSystemEnrollType(hardwareRoute)
            },
            isActive = { true }
        )

        assertEquals(
            listOf(BiometricType.BIOMETRIC_FACE),
            effectiveTypes
        )
    }
}
