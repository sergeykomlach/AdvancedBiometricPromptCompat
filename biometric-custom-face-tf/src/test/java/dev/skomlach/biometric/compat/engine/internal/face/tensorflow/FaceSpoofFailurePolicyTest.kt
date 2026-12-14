package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback
import org.junit.Assert.assertEquals
import org.junit.Test

class FaceSpoofFailurePolicyTest {
    @Test
    fun authenticationSpoofCountsAsFailedAttempt() {
        var failures = 0
        val result = faceSpoofFailureCode(isEnrolling = false) { failures++; null }
        assertEquals(1, failures)
        assertEquals(SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED, result)
    }

    @Test
    fun enrollmentSpoofDoesNotConsumeAuthenticationLockoutBudget() {
        val result = faceSpoofFailureCode(isEnrolling = true) { error("Unexpected lockout write") }
        assertEquals(SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED, result)
    }

    @Test
    fun lockoutTakesPrecedenceOverTheSpoofMessage() {
        for (lockout in listOf(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT,
                AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT)) {
            assertEquals(lockout, faceSpoofFailureCode(isEnrolling = false) { lockout })
        }
    }
}
