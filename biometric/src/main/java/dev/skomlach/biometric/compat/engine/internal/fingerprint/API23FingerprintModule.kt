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
import dev.skomlach.biometric.compat.impl.awaitNativePromptLockout
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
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
        requestListener?.onFailure(
            tag(),
            AuthenticationFailureReason.INTERNAL_ERROR,
            startAuthenticationFailureDescription()
        )
        return
    }

    @Synchronized
    private fun authenticateInternal(
        biometricCryptoObject: BiometricCryptoObject?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?
    ) {
        if (!isAuthenticationActive(listener)) return
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        manager?.let {
            try {
                val cancellationSignal = CancellationSignal()
                originalCancellationSignal?.setOnCancelListener {
                    if (!cancellationSignal.isCanceled)
                        cancellationSignal.cancel()
                }
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")
                val callback: FingerprintManager.AuthenticationCallback =
                    AuthCallback(
                        biometricCryptoObject,
                        restartPredicate,
                        cancellationSignal,
                        listener
                    )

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

                d("$name.authenticate:  Crypto=$crypto")
                // Occasionally, an NPE will bubble up out of FingerprintManager.authenticate
                authCallTimestamp.set(System.currentTimeMillis())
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
        listener?.onFailure(
            tag(),
            AuthenticationFailureReason.INTERNAL_ERROR,
            startAuthenticationFailureDescription()
        )
        return
    }

    internal inner class AuthCallback(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : FingerprintManager.AuthenticationCallback() {
        private var errorTs = 0L
        private val skipTimeout =
            context.resources.getInteger(android.R.integer.config_shortAnimTime)
        private var selfCanceled = false
        private var lockoutPending = false

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            if (!isAuthenticationCurrent(listener)) return
            val code = if (errMsgId < 1000) errMsgId else errMsgId % 1000
            if (lockoutPending && code != FingerprintManager.FINGERPRINT_ERROR_USER_CANCELED) return
            d("$name.onAuthenticationError: $errMsgId-$errString")
            val tmp = System.currentTimeMillis()
            if (!lockoutPending && tmp - errorTs <= skipTimeout)
                return
            errorTs = tmp
            var failureReason = AuthenticationFailureReason.UNKNOWN
            when (code) {
                FingerprintManager.FINGERPRINT_ERROR_NO_FINGERPRINTS -> failureReason =
                    AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED

                FingerprintManager.FINGERPRINT_ERROR_HW_NOT_PRESENT -> failureReason =
                    AuthenticationFailureReason.NO_HARDWARE

                FingerprintManager.FINGERPRINT_ERROR_HW_UNAVAILABLE -> failureReason =
                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE

                FingerprintManager.FINGERPRINT_ERROR_LOCKOUT_PERMANENT -> {
                    recordLockout(permanent = true) {
                        handleFailure(AuthenticationFailureReason.HARDWARE_UNAVAILABLE, errMsgId, errString)
                    }
                    return
                }

                FingerprintManager.FINGERPRINT_ERROR_UNABLE_TO_PROCESS -> failureReason =
                    AuthenticationFailureReason.AUTHENTICATION_FAILED

                FingerprintManager.FINGERPRINT_ERROR_NO_SPACE -> failureReason =
                    AuthenticationFailureReason.SENSOR_FAILED

                FingerprintManager.FINGERPRINT_ERROR_TIMEOUT -> failureReason =
                    AuthenticationFailureReason.TIMEOUT

                FingerprintManager.FINGERPRINT_ERROR_LOCKOUT -> {
                    recordLockout(permanent = false) {
                        handleFailure(AuthenticationFailureReason.LOCKED_OUT, errMsgId, errString)
                    }
                    return
                }

                FingerprintManager.FINGERPRINT_ERROR_USER_CANCELED -> {
                    if (!selfCanceled) {
                        listener?.onCanceled(
                            tag(),
                            AuthenticationFailureReason.CANCELED_BY_USER,
                            errString
                        )
                        cancelAuthentication(listener)
                    }
                    return
                }

                FingerprintManager.FINGERPRINT_ERROR_CANCELED -> {
                    if (!selfCanceled) {
                        listener?.onCanceled(tag(), AuthenticationFailureReason.CANCELED, errString)
                        cancelAuthentication(listener)
                    }
                    return
                }

                else -> {
                    if (!selfCanceled) {
                        listener?.onFailure(tag(), failureReason, errString ?: authenticationErrorWithCodeDescription(errMsgId))
                        if (!isAuthenticationCurrent(listener)) return
                        postCancelTask(listener) {
                            if (cancellationSignal?.isCanceled == false) {
                                selfCanceled = true
                                listener?.onCanceled(
                                    tag(),
                                    AuthenticationFailureReason.CANCELED,
                                    null
                                )
                                cancelAuthentication(listener)
                            }
                        }
                    }
                    return
                }
            }
            handleFailure(failureReason, errMsgId, errString)
        }

        private fun recordLockout(permanent: Boolean, onSettled: () -> Unit) {
            lockoutPending = true
            awaitNativePromptLockout(
                keepHandoffOpen = {},
                ownsAttempt = { isAuthenticationActive(listener) && cancellationSignal?.isCanceled != true },
                record = { canRecord ->
                    if (permanent) {
                        BiometricErrorLockoutPermanentFix.setBiometricSensorPermanentlyLocked(
                            biometricMethod.biometricType, canRecord
                        )
                    } else if (!isLockOut) {
                        BiometricLockoutFix.lockout(biometricMethod.biometricType, canRecord)
                    }
                }
            ) { result ->
                lockoutPending = false
                result.onFailure { e(it) }
                onSettled()
            }
        }

        private fun handleFailure(failureReason: AuthenticationFailureReason, errMsgId: Int, errString: CharSequence?) {
            if (!isAuthenticationCurrent(listener)) return
            if (restartCauseTimeout(failureReason)) {
                selfCanceled = true
                cancellationSignal?.cancel()
                ExecutorHelper.postDelayed({
                    authenticateInternal(biometricCryptoObject, listener, restartPredicate)
                }, skipTimeout.toLong())
            } else
                if (failureReason == AuthenticationFailureReason.TIMEOUT || restartPredicate?.invoke(
                        failureReason
                    ) == true
                ) {
                    listener?.onFailure(tag(), failureReason, errString ?: authenticationErrorWithCodeDescription(errMsgId))
                    if (!isAuthenticationCurrent(listener)) return
                    selfCanceled = true
                    cancellationSignal?.cancel()
                    ExecutorHelper.postDelayed({
                        authenticateInternal(biometricCryptoObject, listener, restartPredicate)
                    }, skipTimeout.toLong())
                } else {
                    when (failureReason) {
                        AuthenticationFailureReason.SENSOR_FAILED,
                        AuthenticationFailureReason.AUTHENTICATION_FAILED -> recordLockout(permanent = false) {
                            reportTerminalFailure(AuthenticationFailureReason.LOCKED_OUT, errMsgId, errString)
                        }
                        else -> reportTerminalFailure(failureReason, errMsgId, errString)
                    }
                }
        }

        private fun reportTerminalFailure(reason: AuthenticationFailureReason, errorCode: Int, message: CharSequence?) {
            if (!isAuthenticationCurrent(listener)) return
            listener?.onFailure(tag(), reason, message ?: authenticationErrorWithCodeDescription(errorCode))
            if (!isAuthenticationCurrent(listener)) return
            postCancelTask(listener) {
                if (cancellationSignal?.isCanceled == false) {
                    selfCanceled = true
                    listener?.onCanceled(tag(), AuthenticationFailureReason.CANCELED, null)
                    cancelAuthentication(listener)
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            if (lockoutPending) return
            if (helpString.isNullOrBlank()) return
            d("$name.onAuthenticationHelp: $helpMsgId-$helpString")
            listener?.onHelp(helpString)
        }

        @Deprecated("Deprecated in Java")
        override fun onAuthenticationSucceeded(result: FingerprintManager.AuthenticationResult?) {
            if (lockoutPending || !isAuthenticationActive(listener)) return
            d("$name.onAuthenticationSucceeded: $result; Crypto=${result?.cryptoObject}")
            val tmp = System.currentTimeMillis()
            if (tmp - errorTs <= skipTimeout || tmp - authCallTimestamp.get() <= skipTimeout)
                return
            errorTs = tmp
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
            if (lockoutPending) return
            d("$name.onAuthenticationFailed: ")
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
        }
    }

}
