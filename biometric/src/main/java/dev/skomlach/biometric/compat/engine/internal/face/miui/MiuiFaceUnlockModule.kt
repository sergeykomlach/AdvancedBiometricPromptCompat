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

package dev.skomlach.biometric.compat.engine.internal.face.miui

import android.annotation.SuppressLint
import androidx.biometric.BiometricPrompt
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.EnrollmentSnapshot
import dev.skomlach.biometric.compat.engine.internal.readHardwareEnrollments
import dev.skomlach.biometric.compat.engine.internal.hardwareEnrollmentId
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.IMiuiFaceManager
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiFaceFactory
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.MiuiFaceManagerImpl
import dev.skomlach.biometric.compat.engine.internal.face.miui.impl.Miuiface
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.TimeUnit


internal object MiuiFaceErrorPolicy {
    fun isCancellation(errorCode: Int): Boolean =
        errorCode == MiuiFaceManagerImpl.ERROR_CANCELED || errorCode == 34
}

class MiuiFaceUnlockModule @SuppressLint("WrongConstant") constructor(listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACE_MIUI) {
    private var manager: IMiuiFaceManager? = null

    init {

        try {
            // TYPE_DEFAULT returns the manager whose support was just checked by the factory.
            manager = MiuiFaceFactory.getFaceManager(MiuiFaceFactory.TYPE_DEFAULT)
            if (manager != null) d("Miui Face supported -> " + MiuiFaceFactory.sCurrentAuthType)
        } catch (e: Throwable) {
            if (DEBUG_MANAGERS)
                e(e, name)
            manager = null
        }
        listener?.initFinished(biometricMethod, this@MiuiFaceUnlockModule)
    }


    internal override fun createEnrollmentReader(): () -> EnrollmentSnapshot = {
        readHardwareEnrollments({ manager?.enrolledFaces }) {
            hardwareEnrollmentId(it.groupId, it.deviceId, it.miuifaceId)
        }
    }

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
                return manager?.isFaceFeatureSupport == true
            } catch (e: Throwable) {

            }

            return false
        }

    override val hasEnrolled: Boolean
        get() {

            try {
                return (manager?.hasEnrolledFaces()
                    ?: IMiuiFaceManager.TEMPLATE_NONE) > IMiuiFaceManager.TEMPLATE_NONE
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
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        manager?.let {
            try {
                val cancellationSignal = CancellationSignal()
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")

                val callback: IMiuiFaceManager.AuthenticationCallback =
                    AuthCallback(
                        biometricCryptoObject,
                        restartPredicate,
                        cancellationSignal,
                        listener
                    )
                if (signalObject.isCanceled || !isAuthenticationActive(listener)) return

                if (!it.isFaceUnlockInited)
                    it.preInitAuthen()
                // Occasionally, an NPE will bubble up out of FingerprintManager.authenticate
                it.authenticate(
                    signalObject,
                    0,
                    callback,
                    ExecutorHelper.handler,
                    TimeUnit.SECONDS.toMillis(30)
                        .toInt()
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
        cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : IMiuiFaceManager.AuthenticationCallback() {
        private val attempt = managerAttempt(listener, cancellationSignal)

        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            val code = when (errMsgId) {
                MiuiFaceManagerImpl.ERROR_BINDER_CALL, MiuiFaceManagerImpl.ERROR_SERVICE_IS_BUSY,
                MiuiFaceManagerImpl.ERROR_SERVICE_IS_IDLE, MiuiFaceManagerImpl.MG_OPEN_CAMERA_FAIL,
                2 -> BiometricPrompt.ERROR_HW_UNAVAILABLE
                66, MiuiFaceManagerImpl.ERROR_TIME_OUT -> BiometricPrompt.ERROR_TIMEOUT
                else -> if (MiuiFaceErrorPolicy.isCancellation(errMsgId)) BiometricPrompt.ERROR_CANCELED else errMsgId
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

        override fun onAuthenticationSucceeded(miuiface: Miuiface?) {
            d("$name.onAuthenticationSucceeded: $miuiface")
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
            //NOTE: unlike other API's, MIUI call this one only for TIMEOUT
            onAuthenticationError(3, null)
        }
    }

}

