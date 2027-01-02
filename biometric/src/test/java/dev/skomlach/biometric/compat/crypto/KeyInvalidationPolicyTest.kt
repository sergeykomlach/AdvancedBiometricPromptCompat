package dev.skomlach.biometric.compat.crypto

import android.security.keystore.KeyProperties
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.KeyProtection
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyInvalidationPolicyTest {
    @Test fun strictOperationsNeedVerifiedIsolationAndEnforcementOnThisWrapper() {
        assertEquals(KeyProtection.UNKNOWN, keyProtection(Int.MAX_VALUE))
        assertEquals(KeyProtection.SOFTWARE, keyProtection(KeyProperties.SECURITY_LEVEL_SOFTWARE))
        assertEquals(KeyProtection.TRUSTED_ENVIRONMENT, keyProtection(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT))
        assertEquals(KeyProtection.STRONGBOX, keyProtection(KeyProperties.SECURITY_LEVEL_STRONGBOX))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = SecretKeySpec(ByteArray(16), "AES")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val bytes = byteArrayOf(42)
        fun result(crypto: BiometricCryptoObject) = setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY, crypto))
        val verified = BiometricCryptoObject.forKeystore(cipher, KeyProtection.TRUSTED_ENVIRONMENT, true)
        for (unverified in listOf(
            verified.copy(), BiometricCryptoObject(cipher = cipher),
            BiometricCryptoObject.forKeystore(cipher, KeyProtection.SOFTWARE, true),
            BiometricCryptoObject.forKeystore(cipher, KeyProtection.UNKNOWN, true),
            BiometricCryptoObject.forKeystore(cipher, KeyProtection.STRONGBOX, false)
        )) {
            assertFalse(unverified.hasVerifiedHardwareBinding)
            assertNull(CryptographyManager.encryptData(bytes, result(unverified), true))
        }
        val encrypted = checkNotNull(CryptographyManager.encryptData(bytes, result(verified), true))
        val opened = Cipher.getInstance("AES/GCM/NoPadding")
        opened.init(Cipher.DECRYPT_MODE, key, cipher.parameters)
        assertNull(CryptographyManager.decryptData(encrypted.data, result(BiometricCryptoObject(cipher = opened)), true))
        val hardware = BiometricCryptoObject.forKeystore(opened, KeyProtection.STRONGBOX, true)
        assertNotNull(CryptographyManager.decryptData(encrypted.data, result(hardware), true))
    }

    @Test fun providerOutageMustNotDeleteExistingKeys() {
        assertEquals(KeyFailure.OTHER, keyFailure(BiometricCryptoException(ProviderException("unavailable"))))
    }

    @Test fun unreadablePreferencesMustNotDeleteExistingKeys() {
        assertEquals(KeyFailure.OTHER, keyFailure(BiometricCryptoException(ProtectedStorageUnavailableException())))
    }

    @Test fun unrecoverableKeyIsNotProofOfPermanentInvalidation() {
        assertEquals(KeyFailure.OTHER, keyFailure(UnrecoverableKeyException("temporarily locked")))
    }
}
