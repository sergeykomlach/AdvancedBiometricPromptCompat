package dev.skomlach.biometric.compat.impl

import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import org.junit.Assert.assertEquals
import org.junit.Test

class StageAuthenticationCallbackTest {
    @Test fun onlyAnOwnedStageCanCancelOnClose() {
        var current = true
        var cancellations = 0
        val stage = object : StageAuthenticationCallback(null, { current }) {
            override fun onCanceled(canceled: Set<AuthenticationResult>) {
                cancellations++
            }
        }
        stage.onUIClosed()
        current = false
        stage.onUIClosed()
        assertEquals(1, cancellations)
    }

    @Test fun onlyCurrentStageCanReportAttemptsAndSystemErrors() {
        val events = mutableListOf<String>()
        val outer = object : BiometricPromptCompat.AuthenticationCallback() {
            override fun onAuthAttemptFailed(type: BiometricType) { events += type.name }
            override fun onSystemPromptError(code: Int, message: CharSequence) {
                events += "$code $message"
            }
        }
        var generation = 1
        val first = StageAuthenticationCallback(outer) { generation == 1 }
        first.onAuthAttemptFailed(BiometricType.BIOMETRIC_BEHAVIOR)
        generation++
        val retry = StageAuthenticationCallback(outer) { generation == 2 }
        first.onSystemPromptError(5, "retired")
        first.onAuthAttemptFailed(BiometricType.BIOMETRIC_BEHAVIOR)
        retry.onAuthAttemptFailed(BiometricType.BIOMETRIC_ANY)
        retry.onSystemPromptError(7, "locked")
        generation++
        retry.onSystemPromptError(5, "late")
        assertEquals(listOf("BIOMETRIC_BEHAVIOR", "BIOMETRIC_ANY", "7 locked"), events)
    }
}
