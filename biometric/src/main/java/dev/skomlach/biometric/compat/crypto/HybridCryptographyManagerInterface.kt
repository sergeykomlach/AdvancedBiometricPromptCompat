package dev.skomlach.biometric.compat.crypto

import javax.crypto.Cipher

class HybridCryptographyManagerInterface : CryptographyManagerInterface {

    internal val biometricKeys = CryptographyManagerInterfaceMarshmallowImpl()
    internal val biometricDelegate: CryptographyManagerInterface get() = biometricKeys

    private val appFlowDelegate: CryptographyManagerInterface =
        AppFlowCryptographyManagerInterface()

    override val version: String
        get() = "hybrid-v2"

    override fun getInitializedCipherForEncryption(
        keyName: String,
        isUserAuthRequired: Boolean
    ): Cipher {
        return delegateFor(keyName).getInitializedCipherForEncryption(keyName, isUserAuthRequired)
    }

    override fun getInitializedCipherForDecryption(
        keyName: String,
        isUserAuthRequired: Boolean,
        initializationVector: ByteArray?
    ): Cipher {
        return delegateFor(keyName).getInitializedCipherForDecryption(
            keyName,
            isUserAuthRequired,
            initializationVector
        )
    }

    override fun deleteKey(keyName: String) {
        val biometricFailure = runCatching { biometricDelegate.deleteKey(keyName) }.exceptionOrNull()
        val appFlowFailure = runCatching { appFlowDelegate.deleteKey(keyName) }.exceptionOrNull()
        if (biometricFailure != null) {
            if (appFlowFailure != null && appFlowFailure !== biometricFailure) biometricFailure.addSuppressed(appFlowFailure)
            throw biometricFailure
        }
        if (appFlowFailure != null) throw appFlowFailure
        AppFlowCryptoRegistry.clear(keyName)
    }

    private fun delegateFor(keyName: String): CryptographyManagerInterface {
        return when (AppFlowCryptoRegistry.getAccessType(keyName)) {
            CryptoAccessType.BIOMETRIC -> biometricDelegate
            CryptoAccessType.APP_FLOW -> appFlowDelegate
        }
    }
}
