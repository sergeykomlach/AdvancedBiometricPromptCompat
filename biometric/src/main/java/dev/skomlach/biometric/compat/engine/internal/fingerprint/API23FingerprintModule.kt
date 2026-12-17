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

package dev.skomlach.biometric.compat.engine.internal.fingerprint

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.EnrollmentSnapshot
import dev.skomlach.biometric.compat.engine.internal.FingerprintEnrollmentReader
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper

@TargetApi(Build.VERSION_CODES.M)
class API23FingerprintModule @SuppressLint("WrongConstant") constructor(listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FINGERPRINT_API23) {
    private var manager: FingerprintManager? = null

    init {

        try {
            manager = ContextCompat.getSystemService(
                context,
                FingerprintManager::class.java
            )
        } catch (e: Throwable) {
            if (DEBUG_MANAGERS)
                e(e, name)

        }


        if (manager == null) {
            try {
                manager = context.getSystemService("fingerprint") as FingerprintManager?
            } catch (e: Throwable) {
                if (DEBUG_MANAGERS)
                    e(e, name)

            }
        }
        listener?.initFinished(biometricMethod, this@API23FingerprintModule)
    }

    override val isUserAuthCanByUsedWithCrypto: Boolean
        get() = true
    internal override fun createEnrollmentReader(): () -> EnrollmentSnapshot =
        { FingerprintEnrollmentReader.read(manager) }

    override fun getManagers(): Set<Any> {
        val managers = HashSet<Any>()
        manager?.let {
            managers.add(it)
        }
        return managers
    }

    override val isManagerAccessible: Boolean
        get() = manager != null
    override val isHardwarePresent: Boolean
        get() {

            try {
                return manager?.isHardwareDetected == true
            } catch (e: Throwable) {

            }

            return false
        }

    override val hasEnrolled: Boolean
        get() {

            try {
                return manager?.hasEnrolledFingerprints() == true
            } catch (e: Throwable) {

            }

            return false
        }

    @Throws(SecurityException::class)
    @Synchronized
    override fun authenticate(
        biometricCryptoObject: BiometricCryptoObject?,
        cancellationSignal: CancellationSignal?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?
    ) {
        if (!isAuthenticationActive(listener)) return
        val requestListener = ownAuthenticationRequest(listener, cancellationSignal)
        if (!isAuthenticationActive(requestListener)) return
        manager?.let {
            try {
                // Why getCancellationSignalObject returns an Object is unexplained
                (if (cancellationSignal == null) null else cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                    ?: throw IllegalArgumentException("CancellationSignal can't be null")

                this.originalCancellationSignal = cancellationSignal
                authenticateInternal(biometricCryptoObject, requestListener, restartPredicate)
                return
            } catch (e: Throwable) {
                e(e, "$name: authenticate failed unexpectedly")
            }
        }
        finishManagerRequest(requestListener, AuthenticationFailureReason.INTERNAL_ERROR, startAuthenticationFailureDescription())
        return
    }

    @Synchronized
    private fun authenticateInternal(
        biometricCryptoObject: BiometricCryptoObject?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?
    ) {
        if (!isAuthenticationActive(listener)) return
        manager?.let {
            try {
                val cancellationSignal = CancellationSignal()
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")
                val callback = AuthCallback(biometricCryptoObject, restartPredicate, cancellationSignal, listener)

                val crypto = if (biometricCryptoObject == null) null else {
                    if (biometricCryptoObject.cipher != null)
                        FingerprintManager.CryptoObject(biometricCryptoObject.cipher)
                    else if (biometricCryptoObject.mac != null)
                        FingerprintManager.CryptoObject(biometricCryptoObject.mac)
                    else if (biometricCryptoObject.signature != null)
                        FingerprintManager.CryptoObject(biometricCryptoObject.signature)
                    else
                        null
                }

                if (signalObject.isCanceled || !isAuthenticationActive(listener)) return
                it.authenticate(
                    crypto,
                    signalObject,
                    0,
                    callback,
                    ExecutorHelper.handler
                )
                return
            } catch (e: Throwable) {
                e(e, "$name: authenticate failed unexpectedly")
            }
        }
        finishManagerRequest(listener, AuthenticationFailureReason.INTERNAL_ERROR, startAuthenticationFailureDescription())
        return
    }

    internal inner class AuthCallback(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : FingerprintManager.AuthenticationCallback() {
        private val attempt = managerAttempt(listener, cancellationSignal)

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            // On Pixel 7a / Android 17, Back in the system prompt reaches FingerprintManager
            // as VENDOR_BASE (1000) + USER_CANCELED, with an unrelated vendor error message.
            val userCanceled = BiometricPrompt.ERROR_USER_CANCELED
            val wrappedUserCancel = errMsgId == 1000 + userCanceled && Build.VERSION.SDK_INT == 37 &&
                Build.DEVICE == "lynx" && Build.MANUFACTURER.equals("Google", ignoreCase = true)
            attempt.handleManagerError(
                errMsgId,
                if (wrappedUserCancel) null else errString,
                restartPredicate,
                frameworkCode = if (wrappedUserCancel) userCanceled else errMsgId
            ) {
                authenticateInternal(biometricCryptoObject, listener, restartPredicate)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            if (!attempt.acceptsFeedback() || helpString.isNullOrBlank()) return
            d("$name.onAuthenticationHelp: $helpMsgId")
            listener?.onHelp(helpString)
        }

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationSucceeded(result: FingerprintManager.AuthenticationResult?) {
            if (!attempt.claimSuccess()) return
            listener?.onSuccess(
                tag(),
                BiometricCryptoObject(
                    result?.cryptoObject?.signature,
                    result?.cryptoObject?.cipher,
                    result?.cryptoObject?.mac
                )
            )
        }

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationFailed() {
            if (!attempt.acceptsFeedback()) return
            d("$name.onAuthenticationFailed: ")
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
        }
    }

}
