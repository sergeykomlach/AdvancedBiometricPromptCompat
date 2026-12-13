package dev.skomlach.biometric.compat

import org.junit.Assert.assertEquals
import org.junit.Test

class BiometricSetupContinuationTest {
    @Test fun automaticSoftwareSetupNeverRequestsSystemEnrollment() {
        val software = BiometricAuthRequest.default().withProvider(BiometricProviderType.SOFTWARE)
        for (type in listOf(BiometricType.BIOMETRIC_ANY, BiometricType.BIOMETRIC_FACE)) {
            val openSettings = needsAutomaticSystemEnrollment(software.withType(type)) {
                error("Software enrollment queried system enrollment")
            }
            assertEquals(BiometricSetupContinuation.ENROLL_SOFTWARE,
                resolveBiometricSetupContinuation(openSettings, true, false))
        }
    }

    @Test fun automaticHardwareSetupStillRequiresAnUnenrolledAvailableSensor() {
        val detected = BiometricAuthState(true, false, false, false)
        for (provider in listOf(BiometricProviderType.HARDWARE, BiometricProviderType.COMBINED)) {
            val request = BiometricAuthRequest.default().withProvider(provider)
            assertEquals(true, needsAutomaticSystemEnrollment(request) {
                assertEquals(BiometricProviderType.HARDWARE, it.provider)
                detected
            })
            assertEquals(false, needsAutomaticSystemEnrollment(request) { detected.copy(enrolled = true) })
            assertEquals(false, needsAutomaticSystemEnrollment(request) { detected.copy(lockedOut = true) })
        }
    }

    @Test fun pocoAndFoldConfirmExistingHardwareThroughAuthentication() {
        assertEquals(BiometricSetupContinuation.CONFIRM_HARDWARE,
            resolveBiometricSetupContinuation(false, false, false))
    }

    @Test fun newSystemEnrollmentCompletesHardwareOnlySetup() {
        assertEquals(BiometricSetupContinuation.COMPLETE_SYSTEM_ENROLLMENT,
            resolveBiometricSetupContinuation(false, false, true))
    }

    @Test fun softwareOnlySetupEnrollsAgainOnEveryInvocation() {
        repeat(2) {
            assertEquals(BiometricSetupContinuation.ENROLL_SOFTWARE,
                resolveBiometricSetupContinuation(false, true, false))
        }
    }

    @Test fun pixel7aEnrolledHardwareDoesNotRequireAnotherConfirmation() {
        assertEquals(BiometricSetupContinuation.ENROLL_SOFTWARE,
            resolveBiometricSetupContinuation(false, true, false))
    }

    @Test fun returningFromHardwareEnrollmentStartsSoftwareEnrollment() {
        assertEquals(BiometricSetupContinuation.ENROLL_SOFTWARE,
            resolveBiometricSetupContinuation(false, true, true))
    }

    @Test fun cancelingRequiredHardwareEnrollmentCannotStartSoftwareEnrollment() {
        for (softwareAvailable in listOf(false, true)) {
            assertEquals(BiometricSetupContinuation.CANCELED,
                resolveBiometricSetupContinuation(true, softwareAvailable, false))
        }
    }

    @Test fun systemEnrollmentAloneCannotSupplyRequestedCrypto() {
        assertEquals(BiometricSetupContinuation.CONFIRM_HARDWARE,
            resolveBiometricSetupContinuation(false, false, true, requiresCrypto = true))
    }
}
