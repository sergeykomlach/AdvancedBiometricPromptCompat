package dev.skomlach.biometric.compat.impl

import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.EnrollTerminalStatus
import dev.skomlach.biometric.compat.resolveEnrollSessionOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionRetryPolicyTest {
    private val face = BiometricType.BIOMETRIC_FACE
    private val voice = BiometricType.BIOMETRIC_VOICE

    @Test
    fun exhaustedRequiredFactorCompletesAllAuthenticationWithThePermissionFailure() {
        val required = setOf(face, voice)
        val faceSucceeded = AuthResult(AuthResult.AuthResultState.SUCCESS, AuthenticationResult(face))
        assertFalse(canRetryAfterPermissionFailure(BiometricConfirmation.ALL, voice, setOf(face)) { required })

        val voiceDenied = AuthenticationResult(voice, reason = AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR)
        val results = mapOf(
            face to faceSucceeded,
            voice to AuthResult(AuthResult.AuthResultState.FATAL_ERROR, voiceDenied)
        )
        assertEquals(
            AuthenticationCompletion.FAILED,
            resolveAuthenticationCompletion(BiometricConfirmation.ALL, required, results)
        )
    }

    @Test
    fun exhaustedRequiredFactorRollsBackPartialAllEnrollment() {
        val admitted = setOf(face, voice)
        val remaining = setOf(face)
        assertFalse(canRetryAfterPermissionFailure(BiometricConfirmation.ALL, voice, remaining) { admitted })

        val failure = AuthenticationResult(voice, reason = AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR)
        val outcome = resolveEnrollSessionOutcome(
            confirmation = BiometricConfirmation.ALL,
            scopeTypes = admitted,
            successResults = setOf(AuthenticationResult(face)),
            confirmedTypes = remaining,
            failureResults = setOf(failure),
            terminal = true
        )
        assertEquals(EnrollTerminalStatus.FAILED, outcome.status)
        assertEquals(setOf(failure), outcome.results)
        assertTrue(outcome.rollbackSuccessfulEnrolls)
    }

    @Test
    fun retriesWithReplacementOrWhenDeniedTypeIsOptional() {
        val required = setOf(face, voice)
        assertTrue(canRetryAfterPermissionFailure(BiometricConfirmation.ALL, voice, required) { required })
        assertTrue(canRetryAfterPermissionFailure(BiometricConfirmation.ALL, voice, setOf(face)) { setOf(face) })
        assertTrue(canRetryAfterPermissionFailure(BiometricConfirmation.ANY, voice, setOf(face)) { setOf(face, voice) })
        assertFalse(canRetryAfterPermissionFailure(BiometricConfirmation.ANY, voice, emptySet()) { setOf(face, voice) })
    }

    @Test
    fun anyEnrollmentWaitsForRemainingFactorWhenLegacyCannotStartOne() {
        val required = setOf(face, voice)
        val voiceUnavailable = AuthResult(
            AuthResult.AuthResultState.FATAL_ERROR,
            AuthenticationResult(voice, reason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
        )
        val results = mapOf(voice to voiceUnavailable)
        assertFalse(isEnrollmentTerminal(BiometricConfirmation.ANY, required, results) { setOf(face) })
        assertTrue(isEnrollmentTerminal(BiometricConfirmation.ALL, required, results) { setOf(face) })

        val faceSucceeded = AuthResult(AuthResult.AuthResultState.SUCCESS, AuthenticationResult(face))
        assertTrue(isEnrollmentTerminal(BiometricConfirmation.ANY, required, results + (face to faceSucceeded)) { setOf(face) })
        assertTrue(isEnrollmentTerminal(BiometricConfirmation.ANY, required, results) { emptySet() })
    }
}
