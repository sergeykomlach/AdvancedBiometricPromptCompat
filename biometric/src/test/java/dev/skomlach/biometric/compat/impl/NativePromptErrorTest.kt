package dev.skomlach.biometric.compat.impl

import androidx.biometric.BiometricPrompt
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricType
import org.junit.Assert.*
import org.junit.Test

class NativePromptErrorTest {
    @Test fun processingErrorsDoNotRecordALockout() {
        val nativeTypes = setOf(BiometricType.BIOMETRIC_FINGERPRINT)
        for (code in listOf(BiometricPrompt.ERROR_UNABLE_TO_PROCESS, BiometricPrompt.ERROR_NO_SPACE,
            BiometricPrompt.ERROR_TIMEOUT, BiometricPrompt.ERROR_VENDOR)) {
            assertTrue(nativePromptLockoutTypes(code, nativeTypes).isEmpty())
        }
    }

    @Test fun reportedLockoutIsScopedToTheTypesAdmittedToTheNativePrompt() {
        val nativeTypes = setOf(BiometricType.BIOMETRIC_FACE)
        for (code in listOf(BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT)) {
            assertEquals(nativeTypes, nativePromptLockoutTypes(code, nativeTypes))
            assertTrue(nativePromptLockoutTypes(code, emptySet()).isEmpty())
        }
    }

    @Test fun terminalSensorErrorsAreClassifiedWithoutRestartingADeadPrompt() {
        assertEquals(AuthenticationFailureReason.AUTHENTICATION_FAILED,
            nativePromptFailureReason(BiometricPrompt.ERROR_UNABLE_TO_PROCESS))
        assertEquals(AuthenticationFailureReason.SENSOR_FAILED,
            nativePromptFailureReason(BiometricPrompt.ERROR_NO_SPACE))
    }

    @Test fun vendorAndUnknownErrorsTerminateOnlyTheNativeBranchForAny() {
        for (code in listOf(BiometricPrompt.ERROR_VENDOR, 999, 1005, 1007, 1009, 1010, 1013, 1999, 2009)) {
            assertEquals(AuthenticationFailureReason.UNKNOWN, nativePromptFailureReason(code))
            val finger = BiometricType.BIOMETRIC_FINGERPRINT
            val voice = BiometricType.BIOMETRIC_VOICE
            val results = mutableMapOf(finger to AuthResult(AuthResult.AuthResultState.FATAL_ERROR, null))
            assertEquals(AuthenticationCompletion.PENDING, resolveApi28Completion(
                BiometricConfirmation.ANY, listOf(finger, voice), emptyList(),
                AuthResult.AuthResultState.FATAL_ERROR, results))
            results[voice] = AuthResult(AuthResult.AuthResultState.SUCCESS, null)
            assertEquals(AuthenticationCompletion.SUCCEEDED, resolveApi28Completion(
                BiometricConfirmation.ANY, listOf(finger, voice), emptyList(),
                AuthResult.AuthResultState.FATAL_ERROR, results))
        }
    }

    @Test fun explicitCancellationRemainsSessionWide() {
        assertEquals(AuthenticationFailureReason.CANCELED, nativePromptFailureReason(BiometricPrompt.ERROR_CANCELED))
        assertEquals(AuthenticationFailureReason.CANCELED_BY_USER, nativePromptFailureReason(BiometricPrompt.ERROR_USER_CANCELED))
        assertEquals(AuthenticationFailureReason.CANCELED_BY_USER, nativePromptFailureReason(BiometricPrompt.ERROR_NEGATIVE_BUTTON))
    }
}
