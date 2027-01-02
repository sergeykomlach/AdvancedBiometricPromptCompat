package dev.skomlach.biometric.compat.crypto

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.StrongBoxUnavailableException
import java.security.ProviderException
import javax.crypto.Cipher
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class StrongBoxFailureTest {
    private class RecordingKeys(private val failure: Exception) : CryptographyManagerInterface {
        val operations = mutableListOf<String>()
        override fun getInitializedCipherForEncryption(keyName: String, isUserAuthRequired: Boolean): Cipher {
            operations.add("encrypt:$keyName:$isUserAuthRequired")
            if (operations.size == 1) throw failure
            return Cipher.getInstance("AES/GCM/NoPadding")
        }
        override fun deleteKey(keyName: String) { operations.add("delete:$keyName") }
        override fun getInitializedCipherForDecryption(
            keyName: String, isUserAuthRequired: Boolean, initializationVector: ByteArray?
        ): Cipher = error("Unexpected decryption")
    }

    @Test fun unavailableHardwareNeverDeletesOrRecreatesABiometricKey() {
        val unavailable = StrongBoxUnavailableException()
        val wrapped = ProviderException(StrongBoxUnavailableException(KeyPermanentlyInvalidatedException()))
        for (failure in listOf(unavailable, wrapped)) {
            val keys = RecordingKeys(failure)
            assertEquals(KeyFailure.STRONGBOX_UNAVAILABLE, keyFailure(failure))
            assertSame(failure, assertThrows(ProviderException::class.java) {
                keys.retryInvalidatedEncryption("record") { keys.getInitializedCipherForEncryption("record", true) }
            })
            assertEquals(listOf("encrypt:record:true"), keys.operations)
        }
    }

    @Test fun permanentInvalidationStillRetriesOnceWithAuthenticationRequired() {
        val keys = RecordingKeys(ProviderException(KeyPermanentlyInvalidatedException()))
        keys.retryInvalidatedEncryption("record") { keys.getInitializedCipherForEncryption("record", true) }
        assertEquals(listOf("encrypt:record:true", "delete:record", "encrypt:record:true"), keys.operations)
    }
}
