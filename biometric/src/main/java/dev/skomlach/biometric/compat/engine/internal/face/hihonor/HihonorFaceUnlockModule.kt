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

import android.view.SurfaceView
import androidx.biometric.BiometricPrompt
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.startWithLegacyCameraPreview
import dev.skomlach.biometric.compat.engine.internal.EnrollmentSnapshot
import dev.skomlach.biometric.compat.engine.internal.readIntegerHardwareEnrollments
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.impl.HihonorFaceManager
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.impl.HihonorFaceManagerFactory
import dev.skomlach.biometric.compat.engine.internal.face.hihonor.impl.HihonorFaceRecognizeManager
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import java.lang.ref.WeakReference


class HihonorFaceUnlockModule(listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACE_HIHONOR) {
    //EMUI 10.1.0
    private var hihonorFaceManagerLegacy: HihonorFaceManager? = null
    private var viewWeakReference = WeakReference<SurfaceView?>(null)

    init {

        try {
            hihonorFaceManagerLegacy = HihonorFaceManagerFactory.getHihonorFaceManager()
            d("$name.hihonorFaceManagerLegacy - $hihonorFaceManagerLegacy")
        } catch (e: Throwable) {
            if (DEBUG_MANAGERS)
                e(e, name)
            hihonorFaceManagerLegacy = null
        }
        listener?.initFinished(biometricMethod, this@HihonorFaceUnlockModule)
    }


    internal override fun createEnrollmentReader(): () -> EnrollmentSnapshot = {
        readIntegerHardwareEnrollments { hihonorFaceManagerLegacy?.getEnrolledTemplates() }
    }

    override fun getManagers(): Set<Any> {
        val managers = HashSet<Any>()
        hihonorFaceManagerLegacy?.let {
            managers.add(it)
        }
        return managers
    }

    override val isManagerAccessible: Boolean
        get() = hihonorFaceManagerLegacy != null
    override val isHardwarePresent: Boolean
        get() {
            try {
                return hihonorFaceManagerLegacy?.isHardwareDetected == true
            } catch (e: Throwable) {

            }

            return false
        }

    override val hasEnrolled: Boolean
        get() {
            try {
                return hihonorFaceManagerLegacy?.hasEnrolledTemplates() == true
            } catch (e: Throwable) {

            }

            return false
        }

    fun setCallerView(targetView: SurfaceView?) {
        d("$name.setCallerView: $targetView")
        viewWeakReference = WeakReference(targetView)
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
        hihonorFaceManagerLegacy?.let {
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
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        hihonorFaceManagerLegacy?.let {
            try {
                val cancellationSignal = CancellationSignal()
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")


                val callback = AuthCallbackLegacy(
                    biometricCryptoObject,
                    restartPredicate,
                    cancellationSignal,
                    listener
                )
                signalObject.setOnCancelListener {
                    it.cancel()
                }
                // Occasionally, an NPE will bubble up out of FingerprintManager.authenticate
                startWithLegacyCameraPreview(
                    viewWeakReference.get(),
                    originalCancellationSignal,
                    cancellationSignal,
                    isActive = { isAuthenticationActive(listener) },
                    onDeferredFailure = { error ->
                        e(error, "$name: authenticate failed unexpectedly")
                        finishManagerRequest(listener, AuthenticationFailureReason.INTERNAL_ERROR, startAuthenticationFailureDescription())
                    }
                ) { view ->
                    synchronized(this@HihonorFaceUnlockModule) {
                        if (!isAuthenticationActive(listener) || cancellationSignal.isCanceled) return@synchronized
                        it.authenticate(callback, view?.holder?.surface)
                    }
                }
                return


            } catch (e: Throwable) {
                e(e, "$name: authenticate failed unexpectedly")
            }
        }
        finishManagerRequest(listener, AuthenticationFailureReason.INTERNAL_ERROR, startAuthenticationFailureDescription())
    }

    private inner class AuthCallbackLegacy(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : HihonorFaceManager.AuthenticatorCallback() {
        private val attempt = managerAttempt(listener, cancellationSignal)

        override fun onAuthenticationError(errMsgId: Int) {
            val code = when (errMsgId) {
                HihonorFaceRecognizeManager.HIHONOR_FACE_AUTH_ERROR_CANCEL -> BiometricPrompt.ERROR_CANCELED
                HihonorFaceRecognizeManager.HIHONOR_FACE_AUTHENTICATOR_FAIL -> BiometricPrompt.ERROR_UNABLE_TO_PROCESS
                HihonorFaceRecognizeManager.HIHONOR_FACE_AUTH_ERROR_HW_UNAVAILABLE -> BiometricPrompt.ERROR_HW_UNAVAILABLE
                HihonorFaceRecognizeManager.HIHONOR_FACE_AUTH_ERROR_TIMEOUT -> BiometricPrompt.ERROR_TIMEOUT
                HihonorFaceRecognizeManager.HIHONOR_FACE_AUTH_ERROR_LOCKED -> BiometricPrompt.ERROR_LOCKOUT
                BiometricPrompt.ERROR_NO_BIOMETRICS -> BiometricPrompt.ERROR_NO_BIOMETRICS
                else -> BiometricPrompt.ERROR_VENDOR
            }
            attempt.handleManagerError(errMsgId, null, restartPredicate, code) {
                authenticateInternal(biometricCryptoObject, listener, restartPredicate)
            }
        }

        override fun onAuthenticationStatus(helpMsgId: Int) {
            if (!attempt.acceptsFeedback()) return
            d("$name.onAuthenticationStatus: $helpMsgId")
        }

        override fun onAuthenticationSucceeded() {
            d("$name.onAuthenticationSucceeded: ")
            if (!attempt.claimSuccess()) return
            listener?.onSuccess(
                tag(),
                BiometricCryptoObject(
                    biometricCryptoObject?.signature,
                    biometricCryptoObject?.cipher,
                    biometricCryptoObject?.mac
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
