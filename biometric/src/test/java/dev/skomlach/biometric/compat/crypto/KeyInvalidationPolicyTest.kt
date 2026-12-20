package dev.skomlach.biometric.compat.crypto

import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyInvalidationPolicyTest {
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
