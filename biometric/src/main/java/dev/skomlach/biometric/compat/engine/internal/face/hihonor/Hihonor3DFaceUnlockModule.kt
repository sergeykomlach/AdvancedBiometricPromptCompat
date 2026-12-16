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

package dev.skomlach.biometric.compat.engine.internal.face.hihonor

import androidx.core.os.CancellationSignal
import com.hihonor.android.facerecognition.FaceManager
import com.hihonor.android.facerecognition.HwFaceManagerFactory
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper


class Hihonor3DFaceUnlockModule(listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACE_HIHONOR3D) {
    private var hihonor3DFaceManager: FaceManager? = null

    init {

        try {
            hihonor3DFaceManager = HwFaceManagerFactory.getFaceManager(context)
            d("$name.hihonor3DFaceManager - $hihonor3DFaceManager")
        } catch (e: Throwable) {
            if (DEBUG_MANAGERS)
                e(e, name)
            hihonor3DFaceManager = null
        }

        listener?.initFinished(biometricMethod, this@Hihonor3DFaceUnlockModule)

    }


    override fun getManagers(): Set<Any> {
        val managers = HashSet<Any>()
        //pass only EMUI 10.1.0 manager
        hihonor3DFaceManager?.let {
            managers.add(it)
        }
        return managers
    }

    override val isManagerAccessible: Boolean
        get() = hihonor3DFaceManager != null
    override val isHardwarePresent: Boolean
        get() {
            try {
                return hihonor3DFaceManager?.isHardwareDetected == true
            } catch (e: Throwable) {

            }
            return false
        }

    override val hasEnrolled: Boolean
        get() {
            try {
                return hihonor3DFaceManager?.hasEnrolledTemplates() == true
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

        hihonor3DFaceManager?.let {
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
        hihonor3DFaceManager?.let {
            try {
                val cancellationSignal = CancellationSignal()
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")

                val crypto = if (biometricCryptoObject == null) null else {
                    if (biometricCryptoObject.cipher != null)
                        FaceManager.CryptoObject(biometricCryptoObject.cipher)
                    else if (biometricCryptoObject.mac != null)
                        FaceManager.CryptoObject(biometricCryptoObject.mac)
                    else if (biometricCryptoObject.signature != null)
                        FaceManager.CryptoObject(biometricCryptoObject.signature)
                    else
                        null
                }
                val callback = AuthCallback3DFace(
                    biometricCryptoObject,
                    restartPredicate,
                    cancellationSignal,
                    listener
                )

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
    }

    private inner class AuthCallback3DFace(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : FaceManager.AuthenticationCallback() {
        private val attempt = managerAttempt(listener, cancellationSignal)

        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            attempt.handleManagerError(errMsgId, errString, restartPredicate) {
                authenticateInternal(biometricCryptoObject, listener, restartPredicate)
            }
        }

        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            if (!attempt.acceptsFeedback()) return
            if (helpString.isNullOrBlank()) return
            listener?.onHelp(helpString)
        }

        override fun onAuthenticationSucceeded(result: FaceManager.AuthenticationResult?) {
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
            d("$name.onAuthenticationFailed: ")
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
        }
    }
}
