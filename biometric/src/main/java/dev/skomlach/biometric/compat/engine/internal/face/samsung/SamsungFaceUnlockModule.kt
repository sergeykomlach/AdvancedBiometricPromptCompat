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

package dev.skomlach.biometric.compat.engine.internal.face.samsung

import android.annotation.SuppressLint
import android.content.Context
import android.view.SurfaceView
import androidx.biometric.BiometricPrompt
import androidx.core.os.CancellationSignal
import com.samsung.android.bio.face.SemBioFaceManager
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.startWithLegacyCameraPreview
import dev.skomlach.biometric.compat.engine.internal.EnrollmentSnapshot
import dev.skomlach.biometric.compat.engine.internal.SamsungEnrollmentReader
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.ref.WeakReference


class SamsungFaceUnlockModule @SuppressLint("WrongConstant") constructor(listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACE_SAMSUNG) {
    companion object {
        const val FACE_ACQUIRED_FAKE = 4
        const val FACE_ACQUIRED_GOOD = 0
        const val FACE_ACQUIRED_INVALID = 2
        const val FACE_ACQUIRED_LOW_QUALITY = 3
        const val FACE_ACQUIRED_MISALIGNED = 7
        const val FACE_ACQUIRED_PROCESS_FAIL = 1
        const val FACE_ACQUIRED_TOO_BIG = 5
        const val FACE_ACQUIRED_TOO_SMALL = 6
        const val FACE_ERROR_CAMERA_FAILURE = 10003
        const val FACE_ERROR_CAMERA_UNAVAILABLE = 10005
        const val FACE_ERROR_CANCELED = 5
        const val FACE_ERROR_HW_UNAVAILABLE = 1
        const val FACE_ERROR_IDENTIFY_FAILURE_BROKEN_DATABASE = 1004
        const val FACE_ERROR_LOCKOUT = 10001
        const val FACE_ERROR_NO_SPACE = 4
        const val FACE_ERROR_TEMPLATE_CORRUPTED = 1004
        const val FACE_ERROR_TIMEOUT = 3
        const val FACE_ERROR_UNABLE_TO_PROCESS = 2
        const val FACE_ERROR_FACE_NOT_RECOGNIZED = 1006
        const val FACE_OK = 0
    }

    private var manager: SemBioFaceManager? = null
    private var viewWeakReference = WeakReference<SurfaceView?>(null)

    init {
        manager = try {
            try {
                SemBioFaceManager.getInstance(context)!!
            } catch (_: Throwable) {
                SemBioFaceManager::class.java.getDeclaredMethod(
                    "getInstance",
                    Context::class.java
                ).apply {
                    isAccessible = true
                }.invoke(null, context) as SemBioFaceManager
            }
        } catch (e: Throwable) {
            if (DEBUG_MANAGERS)
                e(e, name)
            null
        }

        listener?.initFinished(biometricMethod, this@SamsungFaceUnlockModule)
    }

    internal override fun createEnrollmentReader(): () -> EnrollmentSnapshot =
        { SamsungEnrollmentReader.face(manager) }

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
                return manager?.hasEnrolledFaces() == true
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
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        manager?.let {
            try {
                val cancellationSignal = CancellationSignal()
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")

                val callback: SemBioFaceManager.AuthenticationCallback =
                    AuthCallback(
                        biometricCryptoObject,
                        restartPredicate,
                        cancellationSignal,
                        listener
                    )

                // Occasionally, an NPE will bubble up out of SemBioSomeManager.authenticate
                val crypto = if (biometricCryptoObject == null) null else {

                    if (biometricCryptoObject.cipher != null)
                        SemBioFaceManager.CryptoObject(biometricCryptoObject.cipher, null)
                    else if (biometricCryptoObject.mac != null)
                        SemBioFaceManager.CryptoObject(biometricCryptoObject.mac, null)
                    else if (biometricCryptoObject.signature != null)
                        SemBioFaceManager.CryptoObject(biometricCryptoObject.signature, null)
                    else
                        null
                }

                d("$name.authenticate:  Crypto=$crypto")
                val requestBundle = bundle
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
                    synchronized(this@SamsungFaceUnlockModule) {
                        if (!isAuthenticationActive(listener) || cancellationSignal.isCanceled) return@synchronized
                        try {
                            it.authenticate(
                                crypto,
                                signalObject,
                                0,
                                callback,
                                ExecutorHelper.handler,
                                getUserId(),
                                requestBundle,
                                view
                            )
                        } catch (e: Throwable) {
                            it.authenticate(
                                crypto,
                                signalObject,
                                0,
                                callback,
                                ExecutorHelper.handler,
                                view
                            )
                        }
                    }
                }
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
        cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : SemBioFaceManager.AuthenticationCallback() {
        private val attempt = managerAttempt(listener, cancellationSignal)

        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            val code = when (errMsgId) {
                FACE_ERROR_HW_UNAVAILABLE, FACE_ERROR_CAMERA_UNAVAILABLE,
                FACE_ERROR_IDENTIFY_FAILURE_BROKEN_DATABASE, FACE_ERROR_CAMERA_FAILURE ->
                    BiometricPrompt.ERROR_HW_UNAVAILABLE
                FACE_ERROR_UNABLE_TO_PROCESS, FACE_ERROR_FACE_NOT_RECOGNIZED ->
                    BiometricPrompt.ERROR_UNABLE_TO_PROCESS
                FACE_ERROR_NO_SPACE -> BiometricPrompt.ERROR_NO_SPACE
                FACE_ERROR_TIMEOUT -> BiometricPrompt.ERROR_TIMEOUT
                FACE_ERROR_LOCKOUT -> BiometricPrompt.ERROR_LOCKOUT
                FACE_ERROR_CANCELED -> BiometricPrompt.ERROR_CANCELED
                else -> BiometricPrompt.ERROR_VENDOR
            }
            attempt.handleManagerError(errMsgId, errString, restartPredicate, code) {
                authenticateInternal(biometricCryptoObject, listener, restartPredicate)
            }
        }

        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            if (!attempt.acceptsFeedback()) return
            if (helpString.isNullOrBlank()) return
            d("$name.onAuthenticationHelp: $helpMsgId-$helpString")
            listener?.onHelp(helpString)
        }

        override fun onAuthenticationSucceeded(result: SemBioFaceManager.AuthenticationResult?) {
            d("$name.onAuthenticationSucceeded: $result; Crypto=${result?.cryptoObject}")
            if (!attempt.claimSuccess()) return
            listener?.onSuccess(
                tag(),
                BiometricCryptoObject(
                    result?.cryptoObject?.getSignature(),
                    result?.cryptoObject?.getCipher(),
                    result?.cryptoObject?.getMac()
                )
            )
        }

        override fun onAuthenticationFailed() {
            if (!attempt.acceptsFeedback()) return
            d("$name.onAuthenticationFailed: ")
            onAuthenticationError(FACE_ERROR_UNABLE_TO_PROCESS, null)
        }
    }

}

