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

package dev.skomlach.biometric.compat.engine.internal.face.soter

import android.annotation.SuppressLint
import androidx.core.os.CancellationSignal
import com.tencent.soter.core.biometric.BiometricManagerCompat
import com.tencent.soter.core.biometric.FaceManager
import com.tencent.soter.core.model.ConstantsSoter
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.SoterManagers
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper


class SoterFaceUnlockModule @SuppressLint("WrongConstant") constructor(private val listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACE_SOTERAPI) {
    private var manager: BiometricManagerCompat? = null

    init {
        manager = try {
            SoterManagers.create(context, ConstantsSoter.FACEID_AUTH)
        } catch (e: Throwable) {
            if (DEBUG_MANAGERS)
                e(e, name)
            null
        }
        listener?.initFinished(biometricMethod, this@SoterFaceUnlockModule)
    }

    override fun getManagers(): Set<Any> {
        //No way to detect enrollments
        return emptySet()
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
                return manager?.hasEnrolledBiometric() == true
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
        // The SDK's legacy fingerprint implementation returns without a callback on unsupported devices.
        val available = isHardwarePresent
        if (!isAuthenticationActive(listener)) return
        if (!available) {
            finishManagerRequest(listener, AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
            return
        }
        manager?.let {
            try {
                val cancellationSignal = CancellationSignal()
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")
                val callback: BiometricManagerCompat.AuthenticationCallback =
                    AuthCallback(
                        biometricCryptoObject,
                        restartPredicate,
                        cancellationSignal,
                        listener
                    )

                // Occasionally, an NPE will bubble up out of FingerprintManager.authenticate
                val crypto = if (biometricCryptoObject == null) null else {
                    if (biometricCryptoObject.cipher != null)
                        BiometricManagerCompat.CryptoObject(biometricCryptoObject.cipher)
                    else if (biometricCryptoObject.mac != null)
                        BiometricManagerCompat.CryptoObject(biometricCryptoObject.mac)
                    else if (biometricCryptoObject.signature != null)
                        BiometricManagerCompat.CryptoObject(biometricCryptoObject.signature)
                    else
                        null
                }

                if (signalObject.isCanceled || !isAuthenticationActive(listener)) return
                it.authenticate(
                    crypto,
                    0,
                    signalObject,
                    callback,
                    ExecutorHelper.handler,
                    android.os.Bundle.EMPTY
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
    ) : BiometricManagerCompat.AuthenticationCallback() {
        private val attempt = managerAttempt(listener, cancellationSignal)

        override fun onAuthenticationCancelled() = onAuthenticationError(FaceManager.FACE_ERROR_CANCELED, null)

        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            val code = when (errMsgId) {
                ConstantsSoter.ERR_BIOMETRIC_FAIL_MAX -> FaceManager.FACE_ERROR_LOCKOUT
                FaceManager.FACE_ERROR_CAMERA_UNAVAILABLE -> FaceManager.FACE_ERROR_HW_UNAVAILABLE
                FaceManager.FACE_ERROR_HW_UNAVAILABLE, FaceManager.FACE_ERROR_UNABLE_TO_PROCESS,
                FaceManager.FACE_ERROR_TIMEOUT, FaceManager.FACE_ERROR_CANCELED, FaceManager.FACE_ERROR_LOCKOUT -> errMsgId
                else -> FaceManager.FACE_ERROR_VENDOR_BASE
            }
            attempt.handleManagerError(errMsgId, errString, restartPredicate, code) {
                authenticateInternal(biometricCryptoObject, listener, restartPredicate)
            }
        }

        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            if (!attempt.acceptsFeedback()) return
            if (helpString.isNullOrBlank()) return
            d("$name.onAuthenticationHelp: $helpMsgId")
            listener?.onHelp(helpString)
        }

        override fun onAuthenticationSucceeded(result: BiometricManagerCompat.AuthenticationResult?) {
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

        override fun onAuthenticationFailed() {
            if (!attempt.acceptsFeedback()) return
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
        }
    }

}
