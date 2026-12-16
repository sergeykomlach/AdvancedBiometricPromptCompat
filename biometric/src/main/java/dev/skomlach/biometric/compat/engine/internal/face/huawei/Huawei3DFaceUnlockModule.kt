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

package dev.skomlach.biometric.compat.engine.internal.face.huawei

import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.R
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiLocalAuthentication
import dev.skomlach.biometric.compat.utils.SensorAccess
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper


class Huawei3DFaceUnlockModule(listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACE_HUAWEI3D) {
    private val huawei3DFaceManager = HuaweiLocalAuthentication.load(context)

    init {
        listener?.initFinished(biometricMethod, this@Huawei3DFaceUnlockModule)

    }


    override fun getManagers(): Set<Any> {
        val managers = HashSet<Any>()
        huawei3DFaceManager?.manager?.let {
            managers.add(it)
        }
        return managers
    }

    override val isManagerAccessible: Boolean
        get() = huawei3DFaceManager != null
    override val isHardwarePresent: Boolean
        get() {
            try {
                return huawei3DFaceManager?.isHardwareDetected == true
            } catch (e: Throwable) {

            }
            return false
        }

    override val hasEnrolled: Boolean
        get() {
            try {
                return huawei3DFaceManager?.hasEnrolledTemplates() == true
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
        huawei3DFaceManager?.let {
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
        // A grant can be revoked or policy can change between OEM retries.
        val access = if (HuaweiLocalAuthentication.requiresCamera(context)) SensorPrivacyCheck.cameraAccess() else null
        if (!isAuthenticationActive(listener)) return
        when {
            access == SensorAccess.PERMISSION_REQUIRED ->
                finishManagerRequest(listener, AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR,
                    context.getString(dev.skomlach.common.R.string.biometriccompat_camera_permission_required))
            access?.preventsCapture == true ->
                finishManagerRequest(listener, AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
                    context.getString(R.string.biometriccompat_sensor_privacy_start_use_camera_notification_content_title))
            else -> try {
                val manager = checkNotNull(huawei3DFaceManager)
                val cancellationSignal = CancellationSignal()
                val signalObject = cancellationSignal.cancellationSignalObject as android.os.CancellationSignal
                val callback = AuthCallback3DFace(
                    biometricCryptoObject, restartPredicate, cancellationSignal, listener
                )
                if (!cancellationSignal.isCanceled && isAuthenticationActive(listener)) {
                    manager.authenticate(biometricCryptoObject, signalObject, callback, ExecutorHelper.handler)
                }
            } catch (_: SecurityException) {
                finishManagerRequest(listener, AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR,
                    context.getString(R.string.biometriccompat_permession_error))
            } catch (e: Throwable) {
                e(e, "$name: authenticate failed unexpectedly")
                finishManagerRequest(listener, AuthenticationFailureReason.INTERNAL_ERROR,
                    startAuthenticationFailureDescription())
            }
        }
    }

    private inner class AuthCallback3DFace(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) : HuaweiLocalAuthentication.Callback {
        private val attempt = managerAttempt(listener, cancellationSignal)

        override fun onAuthenticationError(code: Int, message: CharSequence?) {
            attempt.handleManagerError(code, message, restartPredicate) {
                authenticateInternal(biometricCryptoObject, listener, restartPredicate)
            }
        }

        override fun onAuthenticationHelp(code: Int, message: CharSequence?) {
            if (!attempt.acceptsFeedback()) return
            if (message.isNullOrBlank()) return
            listener?.onHelp(message)
        }

        override fun onAuthenticationSucceeded(crypto: BiometricCryptoObject) {
            d("$name.onAuthenticationSucceeded")
            if (!attempt.claimSuccess()) return
            listener?.onSuccess(tag(), crypto)
        }

        override fun onAuthenticationFailed() {
            if (!attempt.acceptsFeedback()) return
            d("$name.onAuthenticationFailed: ")
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
        }
    }
}
