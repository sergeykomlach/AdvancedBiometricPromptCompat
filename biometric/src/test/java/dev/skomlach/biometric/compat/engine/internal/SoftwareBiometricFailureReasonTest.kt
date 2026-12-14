package dev.skomlach.biometric.compat.engine.internal

import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback
import dev.skomlach.biometric.compat.engine.core.RestartPredicatesImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftwareBiometricFailureReasonTest {
    @Test
    fun confirmedPresentationAttackCannotRestartAnOtherwiseRetriableFaceFailure() {
        val reason = resolveSoftwareFailureReason(AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
        assertTrue(RestartPredicatesImpl.defaultPredicate().invoke(reason))
        assertFalse(allowsSoftwareRetry(BiometricType.BIOMETRIC_FACE,
            SoftwareBiometricWorkerCallback.ERROR_LIVENESS_REJECTED))
        assertTrue(allowsSoftwareRetry(BiometricType.BIOMETRIC_FACE,
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NO_SPACE))
        assertFalse(allowsSoftwareRetry(BiometricType.BIOMETRIC_BEHAVIOR,
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_NOT_MATCHED))
    }

    @Test
    fun `unreadable lockout is unavailable rather than a retriable mismatch`() {
        assertEquals(AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
            resolveSoftwareFailureReason(AuthenticationFailureReason.AUTHENTICATION_FAILED,
                AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE))
    }
    @Test
    fun `maps temporary lockout error to locked out failure reason`() {
        assertEquals(
            AuthenticationFailureReason.LOCKED_OUT,
            resolveSoftwareLockoutFailureReason(
                AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT
            )
        )
    }

    @Test
    fun `maps permanent lockout error to hardware unavailable failure reason`() {
        assertEquals(
            AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
            resolveSoftwareLockoutFailureReason(
                AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
            )
        )
    }

    @Test
    fun `keeps authentication failed when manager is not locked out`() {
        val resolved = resolveSoftwareFailureReason(
            AuthenticationFailureReason.AUTHENTICATION_FAILED,
            null
        )

        assertEquals(AuthenticationFailureReason.AUTHENTICATION_FAILED, resolved)
    }

    @Test
    fun `upgrades authentication failed to temporary lockout only when manager reports lockout`() {
        val resolved = resolveSoftwareFailureReason(
            AuthenticationFailureReason.AUTHENTICATION_FAILED,
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT
        )

        assertEquals(AuthenticationFailureReason.LOCKED_OUT, resolved)
    }

    @Test
    fun `upgrades sensor failure to permanent unavailability only when manager reports permanent lockout`() {
        val resolved = resolveSoftwareFailureReason(
            AuthenticationFailureReason.SENSOR_FAILED,
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
        )

        assertEquals(AuthenticationFailureReason.HARDWARE_UNAVAILABLE, resolved)
    }
}
