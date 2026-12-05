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
package dev.skomlach.biometric.compat.crypto

import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProperties.BLOCK_MODE_GCM
import android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE
import android.security.keystore.KeyProperties.KEY_ALGORITHM_AES
import android.security.keystore.KeyProperties.PURPOSE_DECRYPT
import android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
import androidx.annotation.RequiresApi
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.contextprovider.AndroidContext.appContext
import java.security.InvalidKeyException
import java.security.KeyStore
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

@RequiresApi(Build.VERSION_CODES.M)
class CryptographyManagerInterfaceMarshmallowImpl internal constructor(
    private val loadKeyStore: () -> KeyStore
) : CryptographyManagerInterface {
    constructor() : this({ KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER_TYPE).apply { load(null) } })

    private companion object {
        const val ANDROID_KEYSTORE_PROVIDER_TYPE = "AndroidKeyStore"
    }

    override val version: String
        get() = "v2"
    private val KEY_NAME = "CryptographyManagerInterfaceMarshmallowImpl-$version"
    private val lock = ReentrantLock()

    override fun getInitializedCipherForEncryption(
        keyName: String,
        isUserAuthRequired: Boolean,
    ): Cipher {
        lock.lock()
        return try {
            val cipher = getCipher()
            val secretKey = getOrCreateSecretKey(
                "$KEY_NAME.$keyName",
                isUserAuthRequired
            )
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            verifyAuthenticationPolicy(secretKey, isUserAuthRequired)
            cipher
        } catch (e: Throwable) {
            if (!isUserAuthRequired || !isNoKeystoreBiometricEnrollment(e)) {
                BiometricLoggerImpl.e(
                    e,
                    "KeyName=$KEY_NAME.$keyName; isUserAuthRequired=$isUserAuthRequired"
                )
            }
            throw e
        } finally {
            lock.unlock()
        }
    }


    override fun getInitializedCipherForDecryption(
        keyName: String,
        isUserAuthRequired: Boolean,
        initializationVector: ByteArray?
    ): Cipher {
        lock.lock()
        return try {
            val iv = requireNotNull(initializationVector?.takeIf { it.isNotEmpty() }) {
                "Initialization vector is required for decryption"
            }
            val secretKey = loadKeyStore().getKey("$KEY_NAME.$keyName", null) as? SecretKey
                ?: throw InvalidKeyException("Biometric decryption key is unavailable")
            val cipher = getCipher()
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            verifyAuthenticationPolicy(secretKey, isUserAuthRequired)
            cipher
        } catch (e: Throwable) {
            if (!isUserAuthRequired || !isNoKeystoreBiometricEnrollment(e)) {
                BiometricLoggerImpl.e(
                    e,
                    "KeyName=$KEY_NAME.$keyName; isUserAuthRequired=$isUserAuthRequired"
                )
            }
            throw e
        } finally {
            lock.unlock()
        }
    }

    override fun deleteKey(keyName: String) {
        lock.lock()
        try {
            loadKeyStore().deleteEntry("$KEY_NAME.$keyName")
        } finally {
            lock.unlock()
        }
    }

    private fun getCipher(): Cipher {
        val transformation = "$KEY_ALGORITHM_AES/$BLOCK_MODE_GCM/$ENCRYPTION_PADDING_NONE"
        return Cipher.getInstance(transformation)
    }

    private fun verifyAuthenticationPolicy(key: SecretKey, required: Boolean) {
        if (!required) return
        val info = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE_PROVIDER_TYPE)
            .getKeySpec(key, KeyInfo::class.java) as KeyInfo
        check(info.isUserAuthenticationRequired && info.userAuthenticationValidityDurationSeconds in -1..0) {
            "Existing key does not require per-operation biometric authentication"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            check(info.userAuthenticationType == KeyProperties.AUTH_BIOMETRIC_STRONG) {
                "Existing key is not restricted to strong biometrics"
            }
        }
    }

    private fun getOrCreateSecretKey(keyName: String, isUserAuthRequired: Boolean): SecretKey {
        // If Secretkey was previously created for that keyName, then grab and return it.

        loadKeyStore().getKey(keyName, null)?.let { return it as SecretKey }

        // if you reach here, then a new SecretKey must be generated for that keyName
        val paramsBuilder = KeyGenParameterSpec.Builder(
            keyName,
            PURPOSE_ENCRYPT or PURPOSE_DECRYPT
        )
        paramsBuilder.apply {
            setBlockModes(BLOCK_MODE_GCM)
            setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
            setRandomizedEncryptionRequired(true)
            setUserAuthenticationRequired(isUserAuthRequired)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                setInvalidatedByBiometricEnrollment(isUserAuthRequired)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                setUserPresenceRequired(false)//TRUE produce error during initialization
                setUserConfirmationRequired(false)//TRUE produce error during encoding
                if (hasStrongBox()) {
                    setIsStrongBoxBacked(true)
                }
            }
            if (isUserAuthRequired) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setUserAuthenticationParameters(
                        0,
                        KeyProperties.AUTH_BIOMETRIC_STRONG
                    )
                } else {
                    setUserAuthenticationValidityDurationSeconds(-1)
                }
            }
        }

        val keyGenParams = paramsBuilder.build()
        val keyGenerator = KeyGenerator.getInstance(
            KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER_TYPE
        )
        keyGenerator.init(keyGenParams)
        return keyGenerator.generateKey()
    }

    private fun hasStrongBox(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            appContext.packageManager
                .hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        } else {
            false
        }
    }

    private fun isNoKeystoreBiometricEnrollment(t: Throwable): Boolean {
        var current: Throwable? = t
        while (current != null) {
            val msg = current.message.orEmpty()
            if (msg.contains("At least one biometric", ignoreCase = true) &&
                msg.contains("must be enrolled to create keys", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }
}
