package dev.skomlach.biometric.compat.crypto

import dev.skomlach.biometric.compat.BiometricCryptographyPurpose
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.AlgorithmParameters
import java.security.Key
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.Provider
import java.security.SecureRandom
import java.security.spec.AlgorithmParameterSpec
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherSpi
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.ShortBufferException
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * New records use a versioned, 20-byte GCM IV (4-byte format + 128 random bits).
 * This is the actual IV passed to GCM, not a replacement for Cipher.iv. Callers must
 * persist the complete IV. Historical records used the provider's 12-byte IV.
 * Historical records encrypted with a protected key still use the normal reader.
 * Reading an older name-derived record requires independently trusted record evidence.
 */
internal object AppFlowCipherFactory {
    private val format = byteArrayOf(0x41, 0x46, 0x04, 0x01)

    fun isVersionedIv(iv: ByteArray): Boolean =
        iv.size == 20 && format.indices.all { iv[it] == format[it] }

    fun isLegacyIv(iv: ByteArray): Boolean {
        if (iv.size == 12) return true
        require(isVersionedIv(iv)) {
            "Unsupported app-flow IV format"
        }
        return false
    }

    fun encrypt(secret: CharArray, salt: ByteArray): Cipher {
        val iv = ByteArray(20).also { SecureRandom().nextBytes(it) }
        format.copyInto(iv)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, deriveKey(secret, salt), GCMParameterSpec(128, iv))
        }
    }

    fun decrypt(secret: CharArray, salt: ByteArray, iv: ByteArray): Cipher {
        isLegacyIv(iv) // Reject unknown IV formats before handing data to the provider.
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, deriveKey(secret, salt), GCMParameterSpec(128, iv))
        }
    }

    fun migrateLegacy(
        keyName: String,
        salt: ByteArray,
        iv: ByteArray,
        trustedRecord: LegacyAppFlowRecord
    ): Cipher {
        require(isLegacyIv(iv)) { "Legacy migration requires a historical IV" }
        val secret = keyName.toCharArray().apply { reverse() }
        val key = try { deriveKey(secret, salt) } finally { secret.fill('\u0000') }
        return Cipher.getInstance("AES/GCM/NoPadding", LegacyReadProvider(trustedRecord)).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
    }

    private fun deriveKey(secret: CharArray, salt: ByteArray): SecretKey {
        val factory = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        } catch (_: NoSuchAlgorithmException) {
            // Android 23–25 provide HmacSHA256 but may not expose this SecretKeyFactory.
            null
        }
        val encoded = if (factory == null) {
            deriveAppFlowKeyWithHmac(secret, salt)
        } else {
            val spec = PBEKeySpec(secret, salt, APP_FLOW_PBKDF2_ITERATIONS, 256)
            try { factory.generateSecret(spec).encoded } finally { spec.clearPassword() }
        }
        return try { SecretKeySpec(encoded, "AES") } finally { encoded.fill(0) }
    }
}

private const val APP_FLOW_PBKDF2_ITERATIONS = 210_000

@JvmSynthetic
internal fun deriveAppFlowKeyWithHmac(secret: CharArray, salt: ByteArray): ByteArray {
    val utf8 = Charsets.UTF_8.encode(CharBuffer.wrap(secret))
    val password = ByteArray(utf8.remaining().coerceAtLeast(1))
    val mac = try {
        utf8.get(password, 0, utf8.remaining())
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
    } finally {
        if (utf8.hasArray()) utf8.array().fill(0)
        password.fill(0)
    }
    // PBKDF2 needs one block for a 256-bit key with HMAC-SHA256.
    mac.update(salt)
    val block = mac.doFinal(byteArrayOf(0, 0, 0, 1))
    val key = block.copyOf()
    try {
        repeat(APP_FLOW_PBKDF2_ITERATIONS - 1) {
            mac.update(block)
            mac.doFinal(block, 0)
            for (i in key.indices) key[i] = (key[i].toInt() xor block[i].toInt()).toByte()
        }
        return key
    } catch (failure: Exception) {
        key.fill(0)
        throw failure
    } finally {
        block.fill(0)
    }
}

// Use the standard provider factory: Android's protected Cipher(spi, ...) constructor
// bypasses SPI initialization. This provider is local to this cipher, never registered globally.
internal class AppFlowDecryption(trustedLegacyRecordSha256: ByteArray?) {
    val legacyRecord = trustedLegacyRecordSha256?.let(::LegacyAppFlowRecord)
}

internal fun BiometricCryptographyPurpose.requiresAppFlowDecryption(decryption: AppFlowDecryption?): Boolean =
    purpose == BiometricCryptographyPurpose.DECRYPT &&
        (decryption != null || initVector?.let(AppFlowCipherFactory::isVersionedIv) == true)

internal class LegacyAppFlowRecord(trustedSha256: ByteArray) {
    private val expectedDigest = trustedSha256.copyOf()

    init {
        require(expectedDigest.size == 32) { "A trusted SHA-256 digest is required" }
    }

    fun verify(iv: ByteArray, aad: ByteArray, ciphertext: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256")
        val aadDigest = digest.digest(aad)
        digest.update(iv)
        digest.update(aadDigest)
        if (!MessageDigest.isEqual(expectedDigest, digest.digest(ciphertext))) {
            throw AEADBadTagException("Legacy app-flow record does not match its trusted digest")
        }
    }
}

private class LegacyReadProvider(trustedRecord: LegacyAppFlowRecord) :
    Provider("AppFlowLegacyRead", 1.0, "Authenticated legacy app-flow decryption") {
    init {
        putService(object : Service(this, "Cipher", "AES/GCM/NoPadding",
            LegacyReadCipherSpi::class.java.name, emptyList(), emptyMap()) {
            override fun newInstance(constructorParameter: Any?): Any = LegacyReadCipherSpi(trustedRecord)
        })
    }
}

/** Buffers ciphertext until the trusted record and the GCM tag have both been checked. */
private class LegacyReadCipherSpi(private val trustedRecord: LegacyAppFlowRecord) : CipherSpi() {
    private val legacy = Cipher.getInstance("AES/GCM/NoPadding")
    private val input = ByteArrayOutputStream()
    private val aad = ByteArrayOutputStream()

    override fun engineSetMode(mode: String) { require(mode.equals("GCM", true)) }
    override fun engineSetPadding(padding: String) { require(padding.equals("NoPadding", true)) }
    override fun engineGetBlockSize() = legacy.blockSize
    override fun engineGetOutputSize(inputLen: Int) = (input.size() + inputLen - 16).coerceAtLeast(0)
    override fun engineGetIV(): ByteArray = legacy.iv
    override fun engineGetParameters(): AlgorithmParameters = legacy.parameters

    override fun engineInit(opmode: Int, key: Key, random: SecureRandom?) {
        throw java.security.InvalidKeyException("GCM parameters required")
    }

    override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameterSpec?, random: SecureRandom?) {
        require(opmode == Cipher.DECRYPT_MODE) { "Legacy compatibility cipher is decryption-only" }
        require(params is GCMParameterSpec && params.tLen == 128 && params.iv.size == 12)
        legacy.init(opmode, key, params, random)
        input.reset()
        aad.reset()
    }

    override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameters?, random: SecureRandom?) =
        engineInit(opmode, key, params?.getParameterSpec(GCMParameterSpec::class.java), random)

    override fun engineUpdate(bytes: ByteArray, offset: Int, length: Int): ByteArray {
        input.write(bytes, offset, length)
        return ByteArray(0)
    }

    override fun engineUpdate(bytes: ByteArray, offset: Int, length: Int, output: ByteArray, outputOffset: Int): Int {
        engineUpdate(bytes, offset, length)
        return 0
    }

    override fun engineUpdateAAD(bytes: ByteArray, offset: Int, length: Int) { aad.write(bytes, offset, length) }
    override fun engineUpdateAAD(src: ByteBuffer) {
        val bytes = ByteArray(src.remaining())
        src.get(bytes)
        aad.write(bytes)
    }

    override fun engineDoFinal(bytes: ByteArray?, offset: Int, length: Int): ByteArray {
        if (bytes != null) input.write(bytes, offset, length)
        val ciphertext = input.toByteArray()
        val associatedData = aad.toByteArray()
        try {
            trustedRecord.verify(legacy.iv, associatedData, ciphertext)
            legacy.updateAAD(associatedData)
            return legacy.doFinal(ciphertext)
        } finally {
            input.reset()
            aad.reset()
            ciphertext.fill(0)
            associatedData.fill(0)
        }
    }

    override fun engineDoFinal(bytes: ByteArray?, offset: Int, length: Int, output: ByteArray, outputOffset: Int): Int {
        if (outputOffset < 0 || output.size - outputOffset < engineGetOutputSize(length)) throw ShortBufferException()
        val plaintext = engineDoFinal(bytes, offset, length)
        return try {
            plaintext.copyInto(output, outputOffset)
            plaintext.size
        } finally { plaintext.fill(0) }
    }
}
