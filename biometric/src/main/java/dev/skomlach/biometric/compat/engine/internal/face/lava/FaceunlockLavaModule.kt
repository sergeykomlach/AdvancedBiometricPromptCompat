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

package dev.skomlach.biometric.compat.engine.internal.face.lava

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.utils.LockType
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper


class FaceunlockLavaModule(private var listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACEUNLOCK_LAVA) {
    private var faceLockHelper: FaceVerifyManager? = null
    private val captureLock = Any()
    @Volatile
    private var facelockProxyListener: ProxyListener? = null
    override var isManagerAccessible = false
    init {
        faceLockHelper = FaceVerifyManager(context)
        isManagerAccessible = faceLockHelper != null
        if (listener != null) {
            listener?.initFinished(biometricMethod, this@FaceunlockLavaModule)
            listener = null
        }
    }


    fun stopAuth() = stopAuth(null)

    private fun stopAuth(owner: ProxyListener?) = synchronized(captureLock) {
        if (owner != null && facelockProxyListener !== owner) return
        facelockProxyListener = null
        faceLockHelper?.stopFaceVerify()
        Unit
    }

    override fun getManagers(): Set<Any> {
        //No way to detect enrollments
        return emptySet()
    }

    // Retrieve all services that can match the given intent
    override val isHardwarePresent: Boolean
        get() {
            val pm = context.packageManager
            if (!pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) {
                return false
            }
            val dpm =
                context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager?
            if (dpm?.getCameraDisabled(null) == true)
                return false

            // Retrieve all services that can match the given intent
            return faceLockHelper?.isFaceUnlockOn == true
        }

    override val hasEnrolled: Boolean
        get() {
            return LockType.isBiometricWeakEnabled("com.prize.faceunlock", context)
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
        // Direct callers can omit cancellation. The service still needs a request-owned teardown.
        val signal = cancellationSignal ?: CancellationSignal()
        val requestListener = ownAuthenticationRequest(listener, signal)
        if (!isAuthenticationActive(requestListener) || signal.isCanceled) return
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        try {
            d("$name: Facelock call authorize")
            val proxy = ProxyListener(biometricCryptoObject, restartPredicate, signal, requestListener)
            signal.setOnCancelListener { stopAuth(proxy) }
            authorize(proxy)
            return
        } catch (e: Throwable) {
            e(e, "$name: authenticate failed unexpectedly")
        }
        ExecutorHelper.post {
            if (isAuthenticationActive(requestListener)) {
                finishManagerRequest(requestListener, AuthenticationFailureReason.INTERNAL_ERROR, startAuthenticationFailureDescription())
            }
        }
    }

    private fun authorize(proxyListener: ProxyListener) = synchronized(captureLock) {
        if (!proxyListener.isActive()) return
        facelockProxyListener = proxyListener
        faceLockHelper?.startOwnedFaceVerify(object : FaceUnlockCallback {
            override fun onFaceVerifyChanged(resultCode: Int, msg: String?) {
                if (facelockProxyListener !== proxyListener || !proxyListener.isActive()) return
                if (resultCode == 1) proxyListener.onAuthenticationSucceeded(null)
                else proxyListener.onAuthenticationError()
            }
        }, onUnavailable = {
            if (facelockProxyListener === proxyListener && proxyListener.isActive()) {
                stopAuth(proxyListener)
                proxyListener.onServiceUnavailable()
            }
        })
        Unit
    }


    inner class ProxyListener(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) {
        private val attempt = NativeAttempt(listener, cancellationSignal)
        internal fun isActive(): Boolean = isAuthenticationActive(listener) && cancellationSignal?.isCanceled != true
        fun onAuthenticationError(): Void? {
            // Only success is identified by this service contract. Other codes cannot establish a lockout.
            if (isActive() && attempt.claimError()) {
                finishManagerRequest(listener, AuthenticationFailureReason.UNKNOWN)
            }
            return null
        }

        internal fun onServiceUnavailable() {
            if (isActive() && attempt.claimError()) {
                finishManagerRequest(listener, AuthenticationFailureReason.HARDWARE_UNAVAILABLE)
            }
        }

        fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?): Void? {
            if (!attempt.acceptsFeedback()) return null
            if (helpString.isNullOrBlank()) return null
            d("$name.onAuthenticationError: $helpMsgId-$helpString")
            return null
        }

        fun onAuthenticationSucceeded(result: Any?): Void? {
            if (!isActive()) return null
            d("$name.onAuthenticationSucceeded $result")
            if (!attempt.claimSuccess()) return null
            try {
                listener?.onSuccess(
                    tag(),
                    BiometricCryptoObject(
                        biometricCryptoObject?.signature,
                        biometricCryptoObject?.cipher,
                        biometricCryptoObject?.mac
                    )
                )
            } finally {
                stopAuth(this)
            }
            return null
        }

        fun onAuthenticationAcquired(acquireInfo: Int): Void? {
            if (!attempt.acceptsFeedback()) return null
            d("$name.onAuthenticationAcquired $acquireInfo")
            return null
        }

        fun onAuthenticationFailed(): Void? {
            if (!attempt.acceptsFeedback()) return null
            d("$name.onAuthenticationFailed")
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
            return null
        }
    }
}

