package dev.skomlach.biometric.compat

import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Test

class AuthenticationSourceTest {
    @Test fun systemCallbackEvidenceSurvivesCryptoRemovalAndFinalDelivery() {
        val any = AuthenticationResult(BiometricType.BIOMETRIC_ANY)
        val pin = any.completedFactor(true) { error("no provider") }
        assertEquals(AuthenticationSource.DEVICE_CREDENTIAL, pin.source)
        assertEquals(any, pin)
        val crypto = BiometricCryptoObject(cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding"))
        for ((type, expected) in listOf(
            BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC to AuthenticationSource.SYSTEM_BIOMETRIC,
            BiometricPrompt.AUTHENTICATION_RESULT_TYPE_UNKNOWN to AuthenticationSource.UNKNOWN,
            12345 to AuthenticationSource.UNKNOWN
        )) {
            val received = systemPromptSuccess(type, crypto)
            for (result in listOf(received, received.withoutCrypto())) {
                val delivered = result.completedFactor(false) { error("no provider") }
                assertEquals(expected, delivered.source)
                assertEquals(result.cryptoObject, delivered.cryptoObject)
                assertEquals(AuthenticationSource.UNKNOWN, delivered.copy().source)
            }
            assertEquals(null, received.withoutCrypto().cryptoObject)
        }
        assertEquals(AuthenticationSource.UNKNOWN, any.completedFactor(false) { null }.source)
    }

    @Test fun capturedProviderDeterminesEachTypedFactor() {
        val face = AuthenticationResult(BiometricType.BIOMETRIC_FACE)
        fun origin(provider: BiometricProviderType?) = face.completedFactor(false) { provider }.source
        assertEquals(AuthenticationSource.LEGACY_HARDWARE, origin(BiometricProviderType.HARDWARE))
        assertEquals(AuthenticationSource.SOFTWARE_BIOMETRIC, origin(BiometricProviderType.SOFTWARE))
        assertEquals(AuthenticationSource.UNKNOWN, origin(null))
        assertEquals(AuthenticationSource.UNKNOWN, face.copy(reason = AuthenticationFailureReason.TIMEOUT)
            .completedFactor(true) { null }.source)
    }
}
