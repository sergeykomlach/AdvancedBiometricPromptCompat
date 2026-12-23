package dev.skomlach.biometric.compose.demo

import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemResultTest {
    @Test fun onlyConfirmedBiometricsShowSuccess() {
        fun status(type: Int) = systemSuccessStatus(AuthenticationResult.Success(null, type))
        assertEquals(R.string.compose_demo_success, status(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC))
        assertEquals(R.string.compose_demo_credential, status(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL))
        assertEquals(R.string.compose_demo_unknown, status(BiometricPrompt.AUTHENTICATION_RESULT_TYPE_UNKNOWN))
    }
}
