package dev.skomlach.biometric.app.signature

import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class SignatureSystemPolicyTest {
    @Test fun requestRequiresNativeHardwareAndKeystoreCryptoRegardlessOfDemoPreferences() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        activity.get().getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE).edit()
            .putBoolean("silent", true).putBoolean("crypto", false).putBoolean("allowDeviceCredentials", true).commit()
        val builder = SignatureSystemPolicy.builder(activity.get())
        try {
            val request = builder.getBiometricAuthRequest()
            assertEquals(BiometricApi.BIOMETRIC_API, request.api)
            assertEquals(BiometricProviderType.HARDWARE, request.provider)
            assertEquals(BiometricTrustLevel.SYSTEM_BIOMETRIC, builder.getBiometricTrustPolicy().minimumTrust)
            assertFalse(builder.getBiometricTrustPolicy().allowBehaviorOnlySuccess)
            assertFalse(builder.isDeviceCredentialFallbackAllowed())
            assertFalse(builder.isSilentAuthEnabled())
            assertEquals(BiometricCryptographyPurpose(BiometricCryptographyPurpose.ENCRYPT), builder.getCryptographyPurpose())
            assertFalse(builder.isCryptoFallbackAllowed())
        } finally { builder.release(); activity.pause().stop().destroy(); BiometricPromptCompat.apiEnabled(true) }
    }

    @Test fun callbackWithoutUsableCryptoCannotAuthorize() {
        assertEquals(SystemBiometricOutcome.FAILED, SignatureSystemPolicy.confirmOperation(emptySet()))
        assertEquals(SystemBiometricOutcome.FAILED,
            SignatureSystemPolicy.confirmOperation(setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY))))
        val emptyCrypto = AuthenticationResult(BiometricType.BIOMETRIC_ANY, BiometricCryptoObject())
        assertEquals(SystemBiometricOutcome.FAILED, SignatureSystemPolicy.confirmOperation(setOf(emptyCrypto)))
    }

    @Test fun appFlowCipherCannotAuthorizeEvenWithAHardwareResultLabel() {
        val crypto = BiometricCryptoObject(cipher = testCipher(),
            cryptoSecurityLevel = CryptoSecurityLevel.APP_FLOW_NOT_BIOMETRIC_BOUND)
        val result = AuthenticationResult(BiometricType.BIOMETRIC_ANY, crypto)
        assertEquals(SystemBiometricOutcome.FAILED, SignatureSystemPolicy.confirmOperation(setOf(result)))
        assertEquals(SystemBiometricOutcome.FAILED, SignatureSystemPolicy.confirmOperation(
            setOf(result.copy(cryptoSecurityLevel = CryptoSecurityLevel.HARDWARE_BACKED))))
    }

    @Test fun authorizedOutcomeRequiresCipherOperationToSucceed() {
        val unusableCipher = Cipher.getInstance("AES/GCM/NoPadding")
        val failedOperation = AuthenticationResult(BiometricType.BIOMETRIC_ANY, BiometricCryptoObject(cipher = unusableCipher))
        assertEquals(SystemBiometricOutcome.FAILED, SignatureSystemPolicy.confirmOperation(setOf(failedOperation)))

        val usableOperation = AuthenticationResult(BiometricType.BIOMETRIC_ANY, BiometricCryptoObject(cipher = testCipher()))
        assertEquals(SystemBiometricOutcome.SUCCEEDED, SignatureSystemPolicy.confirmOperation(setOf(usableOperation)))
    }

    @Test fun cryptoDoesNotAuthorizeAnInvalidAuthenticationResult() {
        val crypto = BiometricCryptoObject(cipher = testCipher())
        val systemResult = AuthenticationResult(BiometricType.BIOMETRIC_ANY, crypto)
        for (invalid in listOf(systemResult.copy(type = BiometricType.BIOMETRIC_BEHAVIOR), systemResult.copy(type = null),
            systemResult.copy(reason = AuthenticationFailureReason.AUTHENTICATION_FAILED))) {
            assertEquals(SystemBiometricOutcome.FAILED, SignatureSystemPolicy.confirmOperation(setOf(invalid)))
        }
    }

    private fun testCipher() = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(ByteArray(16), "AES"))
    }
}
