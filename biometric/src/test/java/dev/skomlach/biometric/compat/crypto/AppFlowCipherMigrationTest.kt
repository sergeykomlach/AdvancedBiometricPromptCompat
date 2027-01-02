package dev.skomlach.biometric.compat.crypto

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.ShortBufferException
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AppFlowCipherMigrationTest {
    private val name = "BiometricModule42"
    private val legacy = name.reversed().toCharArray()
    private val salt = ByteArray(32) { (it + 1).toByte() }
    private val plaintext = "retained app-flow data".toByteArray()

    @Test fun compatibilityKdfPreservesTheExistingUtf8KeyFormat() {
        val password = "secret-\u043a\uD83D\uDD12".toCharArray()
        val derived = deriveAppFlowKeyWithHmac(password, salt)

        assertEquals(
            "f542720b433918b910b5aecb53a78583fc6582720a45c555bb20df54abc18baa",
            derived.joinToString("") { "%02x".format(it) }
        )
    }

    private fun historical(secret: CharArray, aad: ByteArray = byteArrayOf()): Pair<ByteArray, ByteArray> {
        val spec = PBEKeySpec(secret, salt, 210_000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        key.fill(0)
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext) to cipher.iv
    }

    @Test fun protectedRecordsAndExplicitLegacyMigrationSurviveStoreRecreation() {
        val storage = mutableMapOf<String, String>()
        fun store() = AppFlowSecretStore(storage::get) { key, value -> storage[key] = value; true }
        val (oldData, oldIv) = historical(legacy)
        val trustedOldRecord = trustedRecord(oldIv, oldData)
        assertArrayEquals(plaintext, AppFlowCipherFactory.migrateLegacy(name, salt, oldIv, trustedOldRecord).doFinal(oldData))
        val protected = store().getSecret(name, true)
        val (v3Data, v3Iv) = historical(protected)
        val cipher = AppFlowCipherFactory.encrypt(protected, salt)
        val newData = cipher.doFinal(plaintext)
        assertEquals(20, cipher.iv.size)
        assertTrue(AppFlowCipherFactory.isVersionedIv(cipher.iv))
        assertFalse(AppFlowCipherFactory.isVersionedIv(cipher.iv.copyOf().apply { this[0] = 0 }))
        val recreated = store().getSecret(name, false)
        assertArrayEquals(plaintext, AppFlowCipherFactory.decrypt(recreated, salt, v3Iv).doFinal(v3Data))
        assertThrows(AEADBadTagException::class.java) {
            AppFlowCipherFactory.decrypt(recreated, salt, oldIv).doFinal(oldData)
        }
        assertArrayEquals(plaintext, AppFlowCipherFactory.migrateLegacy(name, salt, oldIv, trustedOldRecord).doFinal(oldData))
        assertArrayEquals(plaintext, AppFlowCipherFactory.decrypt(recreated, salt, cipher.iv).doFinal(newData))
        assertNotEquals(String(legacy), storage[name])
    }

    @Test fun migrationAuthorizationCannotBeReusedForDifferentIvOrCiphertextVersion() {
        val (oldData, oldIv) = historical(legacy)
        val first = trustedRecord(oldIv, oldData)
        val (otherData, otherIv) = historical(legacy)
        assertThrows(AEADBadTagException::class.java) {
            AppFlowCipherFactory.migrateLegacy(name, salt, otherIv, first).doFinal(otherData)
        }
        val cipher = AppFlowCipherFactory.encrypt("protected key".toCharArray(), salt)
        val data = cipher.doFinal(plaintext)
        assertThrows(IllegalArgumentException::class.java) {
            AppFlowCipherFactory.migrateLegacy(name, salt, cipher.iv, trustedRecord(cipher.iv, data))
        }
    }

    @Test fun legacyCompatibilityAuthenticatesAadAndBuffersUntilFinal() {
        val aad = "record-42".toByteArray()
        val (data, iv) = historical(legacy, aad)
        val proof = trustedRecord(iv, data, aad)
        val cipher = AppFlowCipherFactory.migrateLegacy(name, salt, iv, proof)
        cipher.updateAAD(ByteBuffer.wrap(aad))
        val pendingOutput = cipher.update(data, 0, 7)
        assertTrue(pendingOutput == null || pendingOutput.isEmpty())
        val output = ByteArray(plaintext.size + 2)
        assertThrows(ShortBufferException::class.java) {
            cipher.doFinal(data, 7, data.size - 7, ByteArray(1), 0)
        }
        val count = cipher.doFinal(data, 7, data.size - 7, output, 2)
        assertEquals(plaintext.size, count)
        assertArrayEquals(plaintext, output.copyOfRange(2, output.size))
        val wrongAad = AppFlowCipherFactory.migrateLegacy(name, salt, iv, proof)
        wrongAad.updateAAD("record-43".toByteArray())
        assertThrows(AEADBadTagException::class.java) { wrongAad.doFinal(data) }
    }

    @Test fun tamperedLegacyDataNeverWritesPlaintext() {
        val (data, iv) = historical(legacy)
        val proof = trustedRecord(iv, data)
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        val output = ByteArray(plaintext.size) { 0x55 }
        val cipher = AppFlowCipherFactory.migrateLegacy(name, salt, iv, proof)
        assertThrows(AEADBadTagException::class.java) { cipher.doFinal(data, 0, data.size, output, 0) }
        assertArrayEquals(ByteArray(output.size) { 0x55 }, output)
    }

    @Test fun explicitAppSecretIsConsumedOnceAndCannotEnableLegacyFallback() {
        val secret = "external secret".toCharArray()
        try {
            AppFlowSessionStore.unlock(name, secret)
            val consumed = AppFlowSessionStore.consumeSecretOrNull(name)!!
            assertArrayEquals(secret, consumed)
            assertNull(AppFlowSessionStore.consumeSecretOrNull(name))
            val (data, iv) = historical(legacy)
            assertThrows(AEADBadTagException::class.java) {
                AppFlowCipherFactory.decrypt(consumed, salt, iv).doFinal(data)
            }
        } finally { AppFlowSessionStore.closeAll() }
    }

    @Test fun unknownIvFormatsAreRejected() {
        for (iv in listOf(ByteArray(20), ByteArray(11))) {
            assertThrows(IllegalArgumentException::class.java) {
                AppFlowCipherFactory.decrypt("protected key".toCharArray(), salt, iv)
            }
        }
    }

    private fun trustedRecord(iv: ByteArray, data: ByteArray, aad: ByteArray = byteArrayOf()): LegacyAppFlowRecord {
        val sha256 = MessageDigest.getInstance("SHA-256")
        return LegacyAppFlowRecord(sha256.digest(iv + sha256.digest(aad) + data))
    }
}
