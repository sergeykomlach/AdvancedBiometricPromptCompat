package dev.skomlach.biometric.compat.crypto

import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BiometricKeyDecryptionTest {
    private val recordIv = ByteArray(12) { it.toByte() }
    private val store = KeyStore.getInstance("PKCS12").apply { load(null) }

    @Test
    fun missingKeyFailsWithoutGeneratingAnAlias() = withoutAndroidLogging {
        val crypto = CryptographyManagerInterfaceMarshmallowImpl { store }

        assertThrows(InvalidKeyException::class.java) {
            crypto.getInitializedCipherForDecryption("existing-record", false, recordIv)
        }
        assertEquals(0, store.size())
    }

    @Test
    fun missingIvFailsBeforeOpeningTheStore() = withoutAndroidLogging {
        val crypto = CryptographyManagerInterfaceMarshmallowImpl { error("Unexpected key store access") }

        assertThrows(IllegalArgumentException::class.java) {
            crypto.getInitializedCipherForDecryption("existing-record", false, null)
        }
    }

    @Test
    fun existingV2AliasAndCiphertextRemainReadable() {
        val key = SecretKeySpec(ByteArray(16) { (it + 1).toByte() }, "AES")
        store.setKeyEntry("CryptographyManagerInterfaceMarshmallowImpl-v2.existing-record", key, charArrayOf(), null)
        val plaintext = "old biometric record".toByteArray()
        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, recordIv))
            doFinal(plaintext)
        }

        val crypto = CryptographyManagerInterfaceMarshmallowImpl { store }
        val decryptionCipher = crypto.getInitializedCipherForDecryption("existing-record", false, recordIv)
        assertArrayEquals(plaintext, decryptionCipher.doFinal(ciphertext))
        assertEquals(1, store.size())
    }

    private fun withoutAndroidLogging(test: () -> Unit) {
        val debug = BiometricLoggerImpl.DEBUG
        try {
            BiometricLoggerImpl.DEBUG = false
            test()
        } finally {
            BiometricLoggerImpl.DEBUG = debug
        }
    }
}
