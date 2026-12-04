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

package dev.skomlach.biometric.compat.engine.internal.face.facelock

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.internal.AbstractBiometricModule
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
import dev.skomlach.biometric.compat.utils.LockType.isBiometricWeakEnabled
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper
import java.lang.ref.WeakReference


class FacelockOldModule(private var listener: LegacyBiometricInitListener?) :
    AbstractBiometricModule(BiometricMethod.FACELOCK) {
    private var faceLockHelper: FaceLockHelper? = null
    private val captureLock = Any()
    private var facelockProxyListener: ProxyListener? = null
    private var viewWeakReference = WeakReference<SurfaceView?>(null)
    override var isManagerAccessible = false


    private fun createFaceLockInterface(proxy: ProxyListener?): FaceLockInterface {
        return object : FaceLockInterface {
            override fun onError(code: Int, msg: String) {
                d("$name:FaceIdInterface.onError $code $msg")
                if (proxy != null) {
                    proxy.onAuthenticationError(code, msg)
                } else finishInitialization(false)
            }

            override fun onAuthorized() {
                d("$name.FaceIdInterface.onAuthorized")
                if (proxy != null) {
                    proxy.onAuthenticationSucceeded(null)
                }
            }

            override fun onConnected() {
                synchronized(this@FacelockOldModule) {
                    d("$name.FaceIdInterface.onConnected")
                    if (proxy == null) {
                        finishInitialization(true)
                    } else {
                        if (!proxy.isActive()) return
                        proxy.onAuthenticationAcquired(0)
                        try {
                            d(name + ".authorize: " + viewWeakReference.get())
                            viewWeakReference.get()?.let { view ->
                                if (view.visibility == View.VISIBLE || view.holder.isCreating) {
                                    startOwnedView(proxy, view)
                                    return
                                } else {
                                    view.holder.addCallback(object : SurfaceHolder.Callback {
                                        override fun surfaceCreated(p0: SurfaceHolder) {
                                            synchronized(this@FacelockOldModule) {
                                                p0.removeCallback(this)
                                                startOwnedView(proxy, view)
                                            }
                                        }

                                        override fun surfaceChanged(
                                            p0: SurfaceHolder,
                                            p1: Int,
                                            p2: Int,
                                            p3: Int
                                        ) {

                                        }

                                        override fun surfaceDestroyed(p0: SurfaceHolder) {

                                        }
                                    })
                                    view.visibility = View.VISIBLE
                                }

                            } ?: kotlin.run {
                                proxy.onAuthenticationError(FaceLockHelper.FACELOCK_CANNT_START,
                                    FaceLockHelper.getMessage(FaceLockHelper.FACELOCK_CANNT_START))
                            }

                        } catch (e: Throwable) {
                            e("$name.FaceIdInterface.onConnected", e)
                        }
                    }
                }
            }

            override fun onDisconnected() {
                d("$name.FaceIdInterface.onDisconnected")
                if (proxy != null) {
                    proxy.onAuthenticationError(
                        FaceLockHelper.FACELOCK_CANCELED,
                        FaceLockHelper.getMessage(FaceLockHelper.FACELOCK_CANCELED)
                    )
                }
                if (proxy == null) finishInitialization(false)
            }
        }
    }

    private fun finishInitialization(available: Boolean) {
        val pending = synchronized(this) {
            val current = listener ?: return
            listener = null
            isManagerAccessible = available
            current
        }
        synchronized(captureLock) {
            if (facelockProxyListener == null) faceLockHelper?.stopFaceLock()
        }
        if (available) ExecutorHelper.startOnBackground { pending.initFinished(biometricMethod, this) }
        else pending.initFinished(biometricMethod, null)
    }

    init {
        val faceLockInterface = createFaceLockInterface(null)
        faceLockHelper = FaceLockHelper(faceLockInterface)
        if (!isHardwarePresent) {
            finishInitialization(false)
        } else {
            faceLockHelper?.initFacelock()
        }
    }


    fun stopAuth() = stopAuth(null)

    private fun stopAuth(expected: ProxyListener?) {
        synchronized(captureLock) {
            if (expected != null && facelockProxyListener !== expected) return
            facelockProxyListener = null
            faceLockHelper?.destroy()
        }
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
            return faceLockHelper?.faceUnlockAvailable() == true
        }

    override val hasEnrolled: Boolean
        get() {
            return isBiometricWeakEnabled("com.android.facelock", context)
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
        if (!isAuthenticationActive(requestListener) || cancellationSignal?.isCanceled == true) return
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        try {
            d("$name: Facelock call authorize")
            val proxy = ProxyListener(biometricCryptoObject, restartPredicate, cancellationSignal, requestListener)
            cancellationSignal?.setOnCancelListener {
                stopAuth(proxy)
            }
            authorize(proxy)
            return
        } catch (e: Throwable) {
            e(e, "$name: authenticate failed unexpectedly")
        }
        requestListener?.onFailure(
            tag(),
            AuthenticationFailureReason.INTERNAL_ERROR,
            startAuthenticationFailureDescription()
        )
    }

    fun setCallerView(targetView: SurfaceView?) {
        d("$name.setCallerView: $targetView")
        viewWeakReference = WeakReference(targetView)
    }

    private fun authorize(proxyListener: ProxyListener) {
        synchronized(captureLock) {
            if (!proxyListener.isActive()) return
            facelockProxyListener = proxyListener
            faceLockHelper?.initFacelock(createFaceLockInterface(proxyListener))
        }
    }

    private fun startOwnedView(proxy: ProxyListener, view: SurfaceView) = synchronized(captureLock) {
        if (facelockProxyListener !== proxy || !proxy.isActive()) return@synchronized
        authCallTimestamp.set(System.currentTimeMillis())
        faceLockHelper?.startFaceLockWithUi(view)
    }


    inner class ProxyListener(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?
    ) {
        private var errorTs = 0L
        private val skipTimeout =
            context.resources.getInteger(android.R.integer.config_shortAnimTime)
        private var selfCanceled = false
        private var lockoutPending = false
        internal fun isActive(): Boolean = isAuthenticationActive(listener) && cancellationSignal?.isCanceled != true
        fun onAuthenticationError(errMsgId: Int, errString: CharSequence?): Void? {
            if (lockoutPending || !isAuthenticationCurrent(listener)) return null
            d("$name.onAuthenticationError: $errMsgId-$errString")
            val tmp = System.currentTimeMillis()
            if (tmp - errorTs <= skipTimeout)
                return null
            errorTs = tmp
            var failureReason = AuthenticationFailureReason.UNKNOWN
            when (if (errMsgId < 1000) errMsgId else errMsgId % 1000) {
                FaceLockHelper.FACELOCK_FAILED_ATTEMPT -> failureReason =
                    AuthenticationFailureReason.AUTHENTICATION_FAILED

                FaceLockHelper.FACELOCK_TIMEOUT -> failureReason =
                    AuthenticationFailureReason.TIMEOUT

                FaceLockHelper.FACELOCK_NO_FACE_FOUND -> failureReason =
                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE

                FaceLockHelper.FACELOCK_NOT_SETUP -> failureReason =
                    AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED

                FaceLockHelper.FACELOCK_CANNT_START, FaceLockHelper.FACELOCK_UNABLE_TO_BIND, FaceLockHelper.FACELOCK_API_NOT_FOUND -> failureReason =
                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE

                else -> {
                    if (!selfCanceled) {
                        listener?.onFailure(tag(), failureReason, errString ?: authenticationErrorWithCodeDescription(errMsgId))
                        if (!isAuthenticationCurrent(listener)) return null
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
                    return null
                }
            }
            if (restartCauseTimeout(failureReason)) {
                selfCanceled = true
                stopAuth(this)
                ExecutorHelper.postDelayed({
                    authenticate(
                        biometricCryptoObject,
                        cancellationSignal,
                        listener,
                        restartPredicate
                    )
                }, skipTimeout.toLong())
            } else
                if (failureReason == AuthenticationFailureReason.TIMEOUT || restartPredicate?.invoke(
                        failureReason
                    ) == true
                ) {
                    listener?.onFailure(tag(), failureReason, errString ?: authenticationErrorWithCodeDescription(errMsgId))
                    if (!isAuthenticationCurrent(listener)) return null
                    selfCanceled = true
                    stopAuth(this)
                    ExecutorHelper.postDelayed({
                        authenticate(
                            biometricCryptoObject,
                            cancellationSignal,
                            listener,
                            restartPredicate
                        )
                    }, 1000)
                } else {
                    if (failureReason == AuthenticationFailureReason.SENSOR_FAILED ||
                        failureReason == AuthenticationFailureReason.AUTHENTICATION_FAILED) {
                        if (!isActive()) return null
                        lockoutPending = true
                        ExecutorHelper.startOnBackground {
                            if (!isActive()) return@startOnBackground
                            val reason = runCatching {
                                if (!isLockOut) BiometricLockoutFix.lockout(biometricMethod.biometricType, ::isActive)
                                AuthenticationFailureReason.LOCKED_OUT
                            }.getOrElse {
                                e(it, "$name: FaceLock lockout failed")
                                AuthenticationFailureReason.INTERNAL_ERROR
                            }
                            ExecutorHelper.post {
                                lockoutPending = false
                                if (isActive()) reportFailureAndCancel(reason, errMsgId, errString)
                            }
                        }
                    } else {
                        reportFailureAndCancel(failureReason, errMsgId, errString)
                    }
                }
            return null
        }

        private fun reportFailureAndCancel(reason: AuthenticationFailureReason, code: Int, message: CharSequence?) {
            listener?.onFailure(tag(), reason, message ?: authenticationErrorWithCodeDescription(code))
            if (!isAuthenticationCurrent(listener)) return
            postCancelTask(listener) {
                if (cancellationSignal?.isCanceled == false) {
                    selfCanceled = true
                    listener?.onCanceled(tag(), AuthenticationFailureReason.CANCELED, null)
                    cancelAuthentication(listener)
                }
            }
        }

        fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?): Void? {
            if (helpString.isNullOrBlank()) return null
            d("$name.onAuthenticationHelp: $helpMsgId-$helpString")
            return null
        }

        fun onAuthenticationSucceeded(result: Any?): Void? {
            if (lockoutPending || !isActive()) return null
            d("$name.onAuthenticationSucceeded $result")
            val tmp = System.currentTimeMillis()
            if (tmp - errorTs <= skipTimeout || tmp - authCallTimestamp.get() <= skipTimeout)
                return null
            errorTs = tmp
            listener?.onSuccess(
                tag(),
                BiometricCryptoObject(
                    biometricCryptoObject?.signature,
                    biometricCryptoObject?.cipher,
                    biometricCryptoObject?.mac
                )
            )
            return null
        }

        fun onAuthenticationAcquired(acquireInfo: Int): Void? {
            d("$name.onAuthenticationAcquired $acquireInfo")
            return null
        }

        fun onAuthenticationFailed(): Void? {
            d("$name.onAuthenticationFailed")
            listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
            return null
        }
    }
}
