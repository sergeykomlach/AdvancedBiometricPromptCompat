package dev.skomlach.biometric.compat.crypto

import javax.crypto.Cipher

internal enum class KeyFailure { INVALIDATED, STRONGBOX_UNAVAILABLE, OTHER }

internal fun keyFailure(error: Throwable): KeyFailure {
    val visited = HashSet<Throwable>()
    var current: Throwable? = error
    var result = KeyFailure.OTHER
    while (current != null && visited.add(current)) {
        // StrongBoxUnavailableException does not exist before API 28. An outage is never
        // sufficient evidence to delete an alias, even if the provider wraps another failure.
        when (current.javaClass.name) {
            "android.security.keystore.StrongBoxUnavailableException" -> return KeyFailure.STRONGBOX_UNAVAILABLE
            "android.security.keystore.KeyPermanentlyInvalidatedException" -> result = KeyFailure.INVALIDATED
        }
        current = current.cause
    }
    return result
}

internal fun CryptographyManagerInterface.biometricEncryptionCipher(name: String): Cipher = try {
    getInitializedCipherForEncryption(name, true)
} catch (error: Exception) {
    if (keyFailure(error) != KeyFailure.INVALIDATED) throw error
    deleteKey(name)
    getInitializedCipherForEncryption(name, true)
}
