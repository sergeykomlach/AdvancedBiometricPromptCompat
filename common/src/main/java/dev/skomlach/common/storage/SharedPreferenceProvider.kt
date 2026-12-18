/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.common.storage

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaDrm
import android.os.Build
import android.os.UserManager
import android.provider.Settings.Secure
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.ContextCompat
import dev.skomlach.common.contextprovider.AndroidContext.appContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.text.Charsets.UTF_8

object SharedPreferenceProvider {
    private val protectedPreferencesCache = ConcurrentHashMap<String, SharedPreferences>()

    fun getPreferences(name: String): SharedPreferences {
        return appContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    fun getProtectedPreferences(name: String): SharedPreferences {
        return protectedPreferencesCache.getOrPut(name) {
            val context = appContext
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || context.isDeviceProtectedStorage) {
                return@getOrPut EncryptedSharedPreferences(context, name)
            }
            EncryptedSharedPreferences(context.createDeviceProtectedStorageContext(), name).withCredentialSource {
                val filename = name.ifEmpty { "${context.packageName}_preferences" }
                context.getSharedPreferences(filename, Context.MODE_PRIVATE) to
                    KeyStorePreferenceMigrationFence(EncryptedSharedPreferences.fileIdentity(context, filename))
            }
        }
    }

    /** Prepare the same lazy keys used by protected reads, without reading or migrating any values. */
    fun warmUpProtectedStorage(vararg names: String) {
        val normalizedNames = names
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        ExecutorHelper.startOnBackground {
            runCatching {
                EncryptedSharedPreferences.warmUpKeystoreKeys()
                normalizedNames.forEach { getProtectedPreferences(it) }
            }.onFailure {
                LogCat.logException(it, "SharedPreferenceProvider.warmUpProtectedStorage")
            }
        }
    }

    data class EncryptionConfig(val password: ByteArray, val salt: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as EncryptionConfig

            if (!password.contentEquals(other.password)) return false
            if (!salt.contentEquals(other.salt)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = password.contentHashCode()
            result = 31 * result + salt.contentHashCode()
            return result
        }

        companion object {
            private const val ANDROID_KEYSTORE = "AndroidKeyStore"
            private const val KEYSTORE_ALIAS = "BiometricCompatProtectedPrefs"
            private const val KEYSTORE_WRAPPED_KEY = "bio_key_v2"
            private const val KEYSTORE_SALT = "bio_hash_v2"
            private const val KEYSTORE_MATERIAL = "bio_material_v3"

            @Volatile
            // Legacy EncryptionConfig callers only. V3 protected preferences always require Keystore.
            var failClosedWhenKeyStoreUnavailable: Boolean = true

            val secondaryInstance: EncryptionConfig by lazy {
                getFileBasedEncryptionConfig()
            }

            /** Migration may read existing legacy keys, but must never generate replacement material. */
            internal val existingLegacyFileInstance: EncryptionConfig? by lazy {
                existingLegacyFileConfig(getDataDir())
            }

            internal fun existingLegacyFileConfig(directory: File): EncryptionConfig? {
                val password = File(directory, "bio_key")
                val salt = File(directory, "bio_hash")
                // Salt alone belongs to the historical device-ID configuration.
                return if (!password.exists()) null else {
                    check(salt.exists()) { "Incomplete legacy key material" }
                    EncryptionConfig(
                        KeyMaterialFile.readOrCreate(password, 32, { error("Legacy key disappeared") }),
                        KeyMaterialFile.readOrCreate(salt, 128, { error("Legacy salt disappeared") })
                    )
                }
            }

            internal val existingLegacyDeviceIdInstance: EncryptionConfig? by lazy {
                getDeviceIdEncryptionConfig(createSalt = false)
            }

            internal fun existingLegacySalt(directory: File): ByteArray? {
                val salt = File(directory, "bio_hash")
                if (!salt.exists()) return null
                return KeyMaterialFile.readOrCreate(salt, 128, { error("Legacy salt disappeared") })
            }

            val legacyDeviceIdInstance: EncryptionConfig? by lazy {
                getDeviceIdEncryptionConfig()
            }

            internal val keystoreOnlyInstance: EncryptionConfig by lazy {
                try {
                    getKeyStoreBackedEncryptionConfig()
                } catch (error: Exception) {
                    throw ProtectedStorageUnavailableException(
                        "Android Keystore is unavailable; v3 protected preferences require its key", error)
                }
            }

            val primaryInstance: EncryptionConfig? by lazy {
                try {
                    keystoreOnlyInstance
                } catch (error: Exception) {
                    if (failClosedWhenKeyStoreUnavailable) {
                        throw ProtectedStorageUnavailableException(
                            "Android Keystore is unavailable; protected preferences fallback is disabled",
                            error
                        )
                    }
                    legacyDeviceIdInstance
                }
            }

            private fun getDataDir(): File {
                val context = appContext
                val dataDir = File(
                    ContextCompat.getDataDir(context)?.absolutePath
                        ?: context.applicationInfo.dataDir
                )
                if (!dataDir.exists()) {
                    dataDir.mkdirs()
                }
                return dataDir
            }

            private fun secureRandomBytes(size: Int): ByteArray {
                val bytes = ByteArray(size)
                try {
                    val random: SecureRandom =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            SecureRandom.getInstanceStrong()
                        } else {
                            SecureRandom()
                        }
                    random.nextBytes(bytes)
                } catch (e: Throwable) {
                    SecureRandom().nextBytes(bytes)
                }
                return bytes
            }

            private fun readOrCreateBytes(fileName: String, size: Int): ByteArray {
                return KeyMaterialFile.readOrCreate(
                    File(getDataDir(), fileName), size, { secureRandomBytes(size) }
                )
            }

            private fun getFileBasedEncryptionConfig(): EncryptionConfig {
                val password = readOrCreateBytes("bio_key", 32)
                val salt = readOrCreateBytes("bio_hash", 128)
                return EncryptionConfig(password, salt)
            }

            private fun getKeyStoreBackedEncryptionConfig(): EncryptionConfig {
                check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { "Keystore AES requires API 23" }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
                    check(userManager?.isUserUnlocked == true) { "Protected key material requires an unlocked user" }
                }
                val directory = getDataDir()
                val material = File(directory, KEYSTORE_MATERIAL)
                val passwordExists = File(directory, KEYSTORE_WRAPPED_KEY).exists()
                val saltExists = File(directory, KEYSTORE_SALT).exists()
                val hasBundle = material.exists()
                if (!hasBundle) check(passwordExists == saltExists) { "Incomplete protected key material" }
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (!keyStore.containsAlias(KEYSTORE_ALIAS)) {
                    check(!hasBundle && !passwordExists) { "Keystore key for existing data is missing" }
                    val keyGenerator = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES,
                        ANDROID_KEYSTORE
                    )
                    keyGenerator.init(
                        KeyGenParameterSpec.Builder(
                            KEYSTORE_ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                        )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setRandomizedEncryptionRequired(true)
                            .build()
                    )
                    keyGenerator.generateKey()
                }
                val secretKey = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                    ?: throw ProtectedStorageUnavailableException("Cannot read protected preferences key")
                if (!hasBundle && passwordExists) {
                    val password = readWrappedBytes(KEYSTORE_WRAPPED_KEY, 32, secretKey)
                    val salt = readWrappedBytes(KEYSTORE_SALT, 128, secretKey)
                    return EncryptionConfig(password, salt)
                }
                val bytes = KeyMaterialFile.readOrCreate(
                    material, 160, { secureRandomBytes(160) },
                    decode = { decryptWithKeyStore(secretKey, it) },
                    encode = { encryptWithKeyStore(secretKey, it) }
                )
                return try {
                    EncryptionConfig(bytes.copyOfRange(0, 32), bytes.copyOfRange(32, 160))
                } finally {
                    bytes.fill(0)
                }
            }

            private fun readWrappedBytes(
                fileName: String,
                size: Int,
                secretKey: SecretKey
            ): ByteArray {
                return KeyMaterialFile.readOrCreate(
                    File(getDataDir(), fileName), size, { error("Missing legacy key material") },
                    decode = { decryptWithKeyStore(secretKey, it) }
                )
            }

            private fun encryptWithKeyStore(secretKey: SecretKey, cleartext: ByteArray): ByteArray {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                val iv = cipher.iv
                val ciphertext = cipher.doFinal(cleartext)
                return byteArrayOf(iv.size.toByte()) + iv + ciphertext
            }

            private fun decryptWithKeyStore(secretKey: SecretKey, encrypted: ByteArray): ByteArray {
                val ivSize = encrypted.firstOrNull()?.toInt() ?: 0
                require(ivSize > 0 && encrypted.size > ivSize + 1)
                val iv = encrypted.copyOfRange(1, 1 + ivSize)
                val ciphertext = encrypted.copyOfRange(1 + ivSize, encrypted.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                return cipher.doFinal(ciphertext)
            }

            private fun getDeviceIdEncryptionConfig(createSalt: Boolean = true): EncryptionConfig? {
                val existingSalt = if (createSalt) null else existingLegacySalt(getDataDir()) ?: return null
                val context = appContext

                @SuppressLint("HardwareIds")
                fun deviceID(): String {
                    var deviceID = ""
                    val obsoleteId = Secure.getString(
                        context.contentResolver,
                        Secure.ANDROID_ID
                    )
                    if (obsoleteId.isNullOrEmpty()) {
                        val commonPsshUuid = UUID(0x1077EFECC0B24D02L, -0x531cc3e1ad1d04b5L)
                        val clearkeyUuid = UUID(-0x1d8e62a7567a4c37L, 0x781AB030AF78D30EL)
                        val widevineUuid = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)
                        val playReadyUuid = UUID(-0x65fb0f8667bfbd7aL, -0x546d19a41f77a06bL)
                        val uuids =
                            listOf(widevineUuid, playReadyUuid, clearkeyUuid, commonPsshUuid)
                        uuids.forEach {
                            if (deviceID.isEmpty()) {
                                try {
                                    val drm = MediaDrm(it)
                                    val drmIdByteArray = try {
                                        drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
                                    } finally {
                                        drm.release()
                                    }
                                    val drmID = Base64.encodeToString(
                                        drmIdByteArray,
                                        Base64.DEFAULT
                                    )
                                    if (!drmID.isNullOrEmpty()) {
                                        deviceID = drmID
                                    }
                                } catch (ignore: Throwable) {
                                }
                            }
                        }
                    } else {
                        deviceID = obsoleteId
                    }

                    return deviceID
                }

                val deviceID = deviceID()
                if (deviceID.isBlank()) return null
                val password = deviceID.reversed().toByteArray(UTF_8)
                val bytes = existingSalt ?: readOrCreateBytes("bio_hash", 128)
                return EncryptionConfig(password, bytes.reversedArray())
            }
        }
    }
}
