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

package dev.skomlach.biometric.compat.engine.internal

import android.os.Bundle
import android.os.Handler
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricCryptoObject
import dev.skomlach.biometric.compat.BundleBuilder
import dev.skomlach.biometric.compat.AuthenticationTrustContext
import dev.skomlach.biometric.compat.softwareBiometricHardwareBackedCryptoUnsupportedDescription
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager
import dev.skomlach.biometric.compat.custom.MicrophoneRecording
import dev.skomlach.biometric.compat.custom.captureTrust
import dev.skomlach.biometric.compat.custom.SoftwareBiometricEnrollment
import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentCommits
import dev.skomlach.biometric.compat.custom.requireReadable
import dev.skomlach.common.storage.SharedPreferenceProvider
import dev.skomlach.common.storage.editProtected
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_LOCKOUT
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_NO_SPACE
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_NOT_MATCHED
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkerCallback.Companion.ERROR_LIVENESS_REJECTED
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_TIMEOUT
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_USER_CANCELED
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityDecision
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSecurityPolicy
import dev.skomlach.biometric.compat.custom.SoftwareBiometricAssuranceLevel
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSessionGuard
import dev.skomlach.biometric.compat.custom.SoftwareBiometricSessionToken
import dev.skomlach.biometric.compat.custom.SoftwareBiometricTerminalState
import dev.skomlach.biometric.compat.custom.SoftwareBiometricRuntime
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.engine.LegacyBiometricInitListener
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModuleState
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.core.interfaces.onTerminalFailure
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.d
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.biometric.compat.readOwnedAuthStatus

internal fun allowsSoftwareRetry(type: BiometricType, code: Int): Boolean =
    type != BiometricType.BIOMETRIC_BEHAVIOR && code != ERROR_LIVENESS_REJECTED

internal fun resolveSoftwareFailureReason(
    baseReason: AuthenticationFailureReason,
    managerLockoutError: Int?
): AuthenticationFailureReason {
    if (baseReason != AuthenticationFailureReason.AUTHENTICATION_FAILED &&
        baseReason != AuthenticationFailureReason.SENSOR_FAILED
    ) {
        return baseReason
    }

    return when (managerLockoutError) {
        CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE -> AuthenticationFailureReason.HARDWARE_UNAVAILABLE
        CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
        CUSTOM_BIOMETRIC_ERROR_LOCKOUT -> resolveSoftwareLockoutFailureReason(managerLockoutError)
        else -> baseReason
    }
}

internal fun resolveSoftwareLockoutFailureReason(
    managerLockoutError: Int
): AuthenticationFailureReason {
    return when (managerLockoutError) {
        CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> AuthenticationFailureReason.HARDWARE_UNAVAILABLE
        else -> AuthenticationFailureReason.LOCKED_OUT
    }
}

class SoftwareBiometricModule internal constructor(
    private val method: BiometricMethod,
    internal val runtime: SoftwareBiometricRuntime?,
    private val listener: LegacyBiometricInitListener?,
    private val dispatchBackground: (Runnable) -> Unit,
    private val dispatchMain: (Runnable) -> Unit
) :
    AbstractBiometricModule(method) {
    internal constructor(
        method: BiometricMethod,
        runtime: SoftwareBiometricRuntime?,
        listener: LegacyBiometricInitListener?
    ) : this(method, runtime, listener, ExecutorHelper::startOnBackground, ExecutorHelper::post)

    // Never derive a software provider's namespace from the shared CUSTOM_* enum descriptor.
    override fun tag(): Int = runtime?.moduleId ?: super.tag()

    internal val manager: AbstractSoftwareBiometricManager?
        get() = runtime?.manager
    private val timeoutHandler = Handler(ExecutorHelper.handler.looper)
    private val sessionGuard = SoftwareBiometricSessionGuard()
    private val enrollmentTracker by lazy {
        EnrollmentChangeTracker(
            readSnapshot = { (manager?.getEnrollmentSnapshot() ?: SoftwareBiometricEnrollment.Unavailable()).toEnrollmentSnapshot() },
            readBaseline = {
                val preferences = softwareEnrollmentPreferences()
                val key = "enrolled_v1_" + tag()
                if (preferences.contains(key)) {
                    decodeEnrollmentBaseline(preferences.getString(key, null))
                } else null
            },
            readLegacyBaseline = {
                SharedPreferenceProvider.getPreferences("BiometricCompat_AbstractModule")
                    .getStringSet("enrolled_" + tag(), null)?.toSet()
            },
            writeBaseline = { snapshot ->
                softwareEnrollmentPreferences().editProtected {
                    putString("enrolled_v1_" + tag(), encodeEnrollmentBaseline(snapshot))
                }
            },
            onError = { e(it, "Software enrollment snapshot unavailable") }
        )
    }

    private fun softwareEnrollmentPreferences() =
        SharedPreferenceProvider.getProtectedPreferences("BiometricCompat_SoftwareEnrollment")

    @Deprecated("Use provider snapshots when an unavailable state must be distinguished from unchanged")
    override val isBiometricEnrollChanged: Boolean
        get() = when (enrollmentTracker.check()) {
            EnrollmentChange.CHANGED -> true
            EnrollmentChange.UNCHANGED -> false
            EnrollmentChange.UNAVAILABLE -> enrollmentTracker.lastConfirmedChange
            EnrollmentChange.UNSUPPORTED -> super.isBiometricEnrollChanged
        }

    override fun updateBiometricEnrollChanged(isActive: () -> Boolean) {
        if (enrollmentTracker.acknowledge(isActive) == EnrollmentChange.UNSUPPORTED) {
            super.updateBiometricEnrollChanged(isActive)
        }
    }

    private fun requireReadableEnrollment() {
        (manager?.getEnrollmentSnapshot() ?: SoftwareBiometricEnrollment.Unavailable()).requireReadable()
    }
    private var activeSessionToken: SoftwareBiometricSessionToken? = null
    private var requestTrustContext: Bundle? = null
    private var enrollBundle: Bundle? = null
    private val enrollmentRollbackScope = java.util.concurrent.atomic.AtomicReference<EnrollmentRollbackScope?>()

    internal fun trackEnrollmentRollback(transaction: SoftwareEnrollmentCommits.Transaction): EnrollmentRollbackScope =
        EnrollmentRollbackScope(transaction.takeIf { manager?.supportsStagedEnrollment == true })
            .also(enrollmentRollbackScope::set)

    internal fun finishEnrollmentRollback(scope: EnrollmentRollbackScope, succeeded: Boolean) {
        enrollmentRollbackScope.compareAndSet(scope, null)
        scope.finish(succeeded)
    }
    private var timeoutRunnable = Runnable {}

    init {
        listener?.initFinished(biometricMethod, this@SoftwareBiometricModule)
    }

    override val priority: Int
        get() = manager?.priority ?: super.priority


    fun rollbackLastEnroll() {
        // Enrollment extras may contain phrases, traces or other provider secrets.
        d("$name: rollbackLastEnroll")
        try {
            manager?.remove(enrollBundle ?: return)
        } catch (error: Exception) {
            e(error, "$name: enrollment rollback unavailable")
        }
    }

    override fun getManagers(): Set<Any> {
        // Retained only for providers that do not implement the typed snapshot contract.
        return manager?.getManagers() ?: emptySet()
    }

    override val isManagerAccessible: Boolean
        get() = getModuleState().managerAccessible
    override val isHardwarePresent: Boolean
        get() {

            val result = try {
                manager?.isHardwareDetected() == true
            } catch (e: Throwable) {
                false
            }
            d("$name: isHardwareDetected=$result")
            return result
        }

    override val isLockOut: Boolean
        get() {
            val result = try {
                manager?.isLockedOut() == true
            } catch (e: Throwable) {
                true
            }
            d("$name: isLockOut=$result")
            return result
        }

    val isPermanentlyLockedOut: Boolean
        get() {
            val result = try {
                manager?.getLockoutError() == CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
            } catch (e: Throwable) {
                false
            }
            d("$name: isPermanentlyLockedOut=$result")
            return result
        }

    override val hasEnrolled: Boolean
        get() {

            val result = try {
                requireReadableEnrollment()
                manager?.hasEnrolledBiometric() == true
            } catch (e: Throwable) {
                false
            }
            d("$name: hasEnrolled=$result")
            return result
        }

    override fun getModuleState(): BiometricModuleState = readSoftwareModuleState(
        managerPresent = manager != null,
        moduleLockedOut = false,
        hardwareDetected = { manager?.isHardwareDetected() == true },
        hasEnrollment = {
            requireReadableEnrollment()
            manager?.hasEnrolledBiometric() == true
        },
        lockoutError = { manager?.getLockoutError() },
        onError = { e(it, "$name: software state unavailable") },
        managerLockedOut = { manager?.isLockedOut() == true }
    )

    @Throws(SecurityException::class)
    @Synchronized
    override fun authenticate(
        biometricCryptoObject: BiometricCryptoObject?,
        cancellationSignal: CancellationSignal?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?
    ) = authenticateWithExtras(biometricCryptoObject, cancellationSignal, listener, restartPredicate, bundle)

    @Synchronized
    internal fun authenticateWithExtras(
        biometricCryptoObject: BiometricCryptoObject?,
        cancellationSignal: CancellationSignal?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?,
        extras: Bundle?
    ) {
        if (!isAuthenticationActive(listener)) return
        val requestListener = ownAuthenticationRequest(listener, cancellationSignal)
        if (!isAuthenticationActive(requestListener)) return
        var requestToken: SoftwareBiometricSessionToken? = null
        var requestTimeout = timeoutRunnable
        manager?.let {
            try {
                activeSessionToken?.let { previous ->
                    sessionGuard.tryTerminate(previous, SoftwareBiometricTerminalState.CANCELLED)
                }
                val sessionToken = sessionGuard.start()
                // Keep the provider input with this request, never on the shared module.
                val input = extras?.let(::Bundle)
                requestTrustContext = AuthenticationTrustContext.snapshot(input)
                requestToken = sessionToken
                activeSessionToken = sessionToken
                // Why getCancellationSignalObject returns an Object is unexplained
                (if (cancellationSignal == null) null else cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                    ?: throw IllegalArgumentException("CancellationSignal can't be null")

                this.originalCancellationSignal = cancellationSignal
                val sessionGate = SoftwareBiometricCallbackGate(
                    sessionGuard, sessionToken, { cancellationSignal?.isCanceled != false },
                    android.os.SystemClock::elapsedRealtime
                )
                timeoutHandler.removeCallbacks(timeoutRunnable)
                timeoutHandler.postDelayed(Runnable {
                    sessionGate.terminate(SoftwareBiometricTerminalState.EXPIRED) {
                        try {
                            requestListener?.onTerminalFailure(
                                tag(), AuthenticationFailureReason.TIMEOUT, manager?.getTimeoutMessage()
                            )
                        } finally {
                            cancellationSignal?.cancel()
                        }
                    }
                }.also {
                    timeoutRunnable = it
                    requestTimeout = it
                }, 30_000L)
                authenticateInternal(
                    biometricCryptoObject,
                    requestListener,
                    restartPredicate,
                    sessionToken,
                    input
                )
                return
            } catch (error: Throwable) {
                e(error, "$name: authenticate failed unexpectedly")
                timeoutHandler.removeCallbacks(requestTimeout)
                requestToken?.let { sessionGuard.tryTerminate(it, SoftwareBiometricTerminalState.CANCELLED) }
                cancellationSignal?.cancel()
                if (error is dev.skomlach.common.storage.ProtectedStorageUnavailableException) {
                    requestListener?.onFailure(tag(), AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
                        startAuthenticationFailureDescription())
                    return
                }
            }
        }
        requestListener?.onFailure(
            tag(),
            AuthenticationFailureReason.INTERNAL_ERROR,
            startAuthenticationFailureDescription()
        )
        return
    }

    private fun authenticateInternal(
        biometricCryptoObject: BiometricCryptoObject?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?,
        sessionToken: SoftwareBiometricSessionToken,
        input: Bundle?
    ) {
        readOwnedAuthStatus(dispatchBackground, dispatchMain,
            { isAuthenticationActive(listener) && sessionGuard.isActive(sessionToken) },
            ::requireReadableEnrollment
        ) { readable ->
            launchPreparedAuthentication(biometricCryptoObject, listener, restartPredicate, sessionToken, input, readable)
        }
    }

    @Synchronized
    private fun launchPreparedAuthentication(
        biometricCryptoObject: BiometricCryptoObject?,
        listener: AuthenticationListener?,
        restartPredicate: RestartPredicate?,
        sessionToken: SoftwareBiometricSessionToken,
        input: Bundle?,
        readable: Result<Unit>
    ) {
        if (!isAuthenticationActive(listener)) return
        val originalSignal = originalCancellationSignal
        val sessionTimeout = timeoutRunnable
        // A delayed retry must not rebind the newer session's cancellation signal or SDK.
        if (!sessionGuard.isActive(sessionToken) || originalSignal?.isCanceled != false) return
        d("$name.authenticate - $biometricMethod; Crypto=$biometricCryptoObject")
        manager?.let {
            try {
                val request = input?.let(::Bundle)
                val recording = MicrophoneRecording.consume(runtime, request)
                val capture = checkNotNull(runtime).captureTrust(microphone = recording != null)
                if (!AuthenticationTrustContext.hasConsistentOperation(request, requestTrustContext) ||
                    !AuthenticationTrustContext.permits(requestTrustContext, capture.profile, capture.trusted)) {
                    if (!sessionGuard.tryTerminate(sessionToken, SoftwareBiometricTerminalState.FAILED)) return
                    timeoutHandler.removeCallbacks(sessionTimeout)
                    try {
                        listener?.onTerminalFailure(tag(), AuthenticationFailureReason.INSUFFICIENT_TRUST,
                            context.getString(dev.skomlach.biometric.compat.R.string.biometriccompat_authentication_trust_required))
                    } finally {
                        originalSignal.cancel()
                    }
                    return
                }
                // Build the provider-facing object once so the common gate and provider
                // invocation observe the same cryptographic request.
                val crypto = if (biometricCryptoObject == null) null else {
                    if (biometricCryptoObject.cipher != null)
                        AbstractSoftwareBiometricManager.CryptoObject(biometricCryptoObject.cipher)
                    else if (biometricCryptoObject.mac != null)
                        AbstractSoftwareBiometricManager.CryptoObject(biometricCryptoObject.mac)
                    else if (biometricCryptoObject.signature != null)
                        AbstractSoftwareBiometricManager.CryptoObject(biometricCryptoObject.signature)
                    else
                        null
                }
                val securityDecision = SoftwareBiometricSecurityPolicy.evaluate(
                    profile = capture.profile,
                    requestedType = biometricMethod.biometricType,
                    cryptoObject = crypto,
                    trustedCapture = capture.trusted,
                    compatibilityCapture = capture.profile.assurance ==
                        SoftwareBiometricAssuranceLevel.LEGACY_COMPATIBILITY
                )
                if (securityDecision != SoftwareBiometricSecurityDecision.ALLOW ||
                    (biometricCryptoObject.hasUsableCrypto() && !it.supportsCryptoObject)
                ) {
                    timeoutHandler.removeCallbacks(sessionTimeout)
                    listener?.onFailure(
                        tag(),
                        AuthenticationFailureReason.CRYPTO_ERROR,
                        softwareBiometricHardwareBackedCryptoUnsupportedDescription(name)
                    )
                    originalSignal.cancel()
                    return
                }
                val cancellationSignal = CancellationSignal()
                originalSignal.setOnCancelListener {
                    sessionGuard.tryTerminate(
                        sessionToken,
                        SoftwareBiometricTerminalState.CANCELLED
                    )
                    if (!cancellationSignal.isCanceled) {
                        timeoutHandler.removeCallbacks(sessionTimeout)
                        cancellationSignal.cancel()
                    }
                }
                // Why getCancellationSignalObject returns an Object is unexplained
                val signalObject =
                    (cancellationSignal.cancellationSignalObject as android.os.CancellationSignal?)
                        ?: throw IllegalArgumentException("CancellationSignal can't be null")
                // Recheck after preparation: unavailable templates must never reach the provider.
                readable.getOrThrow()
                val scope = enrollmentRollbackScope.get()
                val enrollmentId = if (requestTrustContext?.getBoolean(BundleBuilder.ENROLL, false) == true) {
                    scope?.nextId() ?: provisionalEnrollment { name -> name }
                } else null
                val extras = convertBundleToCustom(request, scope, enrollmentId)
                    ?: throw IllegalArgumentException("Bundle should be not NULL")
                val callback: AbstractSoftwareBiometricManager.AuthenticationCallback =
                    AuthCallback(
                        biometricCryptoObject,
                        restartPredicate,
                        cancellationSignal,
                        listener,
                        sessionToken,
                        input,
                        recording = recording,
                        onEnrollmentSucceeded = { enrollmentId?.let { scope?.confirm(it) } }
                    )

                d("$name.authenticate:  Crypto=$crypto")
                if (!isAuthenticationActive(listener) || !sessionGuard.isActive(sessionToken) || cancellationSignal.isCanceled) return
                it.authenticate(
                    crypto,
                    0,
                    signalObject,
                    callback,
                    ExecutorHelper.handler,
                    extras
                )
                return
            } catch (error: Throwable) {
                e(error, "$name: authenticate failed unexpectedly")
                timeoutHandler.removeCallbacks(sessionTimeout)
                sessionGuard.tryTerminate(sessionToken, SoftwareBiometricTerminalState.CANCELLED)
                originalSignal.cancel()
                if (error is dev.skomlach.common.storage.ProtectedStorageUnavailableException) {
                    listener?.onFailure(tag(), AuthenticationFailureReason.HARDWARE_UNAVAILABLE,
                        startAuthenticationFailureDescription())
                    return
                }
            }
        }
        listener?.onFailure(
            tag(),
            AuthenticationFailureReason.INTERNAL_ERROR,
            startAuthenticationFailureDescription()
        )
        return
    }

    private fun BiometricCryptoObject?.hasUsableCrypto(): Boolean {
        return this?.cipher != null || this?.mac != null || this?.signature != null
    }

    private fun convertBundleToCustom(
        request: Bundle?, scope: EnrollmentRollbackScope?, enrollmentId: String?
    ): Bundle? {
        val extras = request ?: return null
        if (enrollmentId != null) {
            // Only the provider's fresh provisional ID can be rolled back.
            // Rollback needs the provider's enrollment handle, never the PCM or trace.
            val enrolledExtras = checkNotNull(manager).getEnrollBundle(enrollmentId)
            extras.putAll(enrolledExtras)
            enrollBundle = enrolledExtras
            scope?.record(enrollmentId) {
                runCatching { manager?.remove(enrolledExtras) }.onFailure { e(it) }
            }
        } else enrollBundle = null

        return extras
    }

    internal inner class AuthCallback(
        private val biometricCryptoObject: BiometricCryptoObject?,
        private val restartPredicate: RestartPredicate?,
        private val cancellationSignal: CancellationSignal?,
        private val listener: AuthenticationListener?,
        private val sessionToken: SoftwareBiometricSessionToken,
        private val input: Bundle?,
        private val recording: MicrophoneRecording? = null,
        private val sessionTimeout: Runnable = timeoutRunnable,
        private val onEnrollmentSucceeded: () -> Unit = {}
    ) : SoftwareBiometricSessionCallback(
        SoftwareBiometricCallbackGate(
            sessionGuard, sessionToken,
            { cancellationSignal?.isCanceled != false || originalCancellationSignal?.isCanceled != false },
            android.os.SystemClock::elapsedRealtime
        ),
        {
            timeoutHandler.removeCallbacks(sessionTimeout)
            // Teardown before notification: the listener may immediately start a new flow.
            cancelAuthentication(listener)
            listener?.onCanceled(tag(), AuthenticationFailureReason.CANCELED, null)
        }
    ) {
        private val trustContextSnapshot = requestTrustContext
        private var errorTs = 0L
        private val skipTimeout =
            context.resources.getInteger(android.R.integer.config_shortAnimTime)
        override fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            callbackGate.dispatch { handleAuthenticationError(errMsgId, errString) }
        }

        private fun handleAuthenticationError(errMsgId: Int, errString: CharSequence?) {
            if (!isAuthenticationCurrent(listener)) return
            d("$name.onAuthenticationError: $errMsgId-$errString")
            val tmp = System.currentTimeMillis()
            if (tmp - errorTs <= skipTimeout)
                return
            errorTs = tmp
            val code = if (errMsgId < 1000) errMsgId else errMsgId % 1000
            processAuthenticationError(code, errString)
        }

        private fun processAuthenticationError(code: Int, errString: CharSequence?) {
            var failureReason = AuthenticationFailureReason.UNKNOWN
            when (code) {
                CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC -> failureReason =
                    AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED

                CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT -> failureReason =
                    AuthenticationFailureReason.NO_HARDWARE

                CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE -> failureReason =
                    AuthenticationFailureReason.HARDWARE_UNAVAILABLE

                CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS -> failureReason =
                    AuthenticationFailureReason.MISSING_PERMISSIONS_ERROR

                CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> {
                    failureReason = AuthenticationFailureReason.HARDWARE_UNAVAILABLE
                }

                CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS -> failureReason =
                    if (biometricMethod.biometricType == BiometricType.BIOMETRIC_BEHAVIOR)
                        AuthenticationFailureReason.SENSOR_FAILED else AuthenticationFailureReason.AUTHENTICATION_FAILED

                ERROR_LIVENESS_REJECTED,
                CUSTOM_BIOMETRIC_ERROR_NOT_MATCHED -> failureReason =
                    AuthenticationFailureReason.AUTHENTICATION_FAILED

                CUSTOM_BIOMETRIC_ERROR_NO_SPACE -> failureReason =
                    AuthenticationFailureReason.SENSOR_FAILED

                CUSTOM_BIOMETRIC_ERROR_TIMEOUT -> failureReason =
                    AuthenticationFailureReason.TIMEOUT

                CUSTOM_BIOMETRIC_ERROR_LOCKOUT -> {
                    failureReason = AuthenticationFailureReason.LOCKED_OUT
                }

                CUSTOM_BIOMETRIC_ERROR_USER_CANCELED -> {
                    callbackGate.terminate(SoftwareBiometricTerminalState.CANCELLED) {
                        timeoutHandler.removeCallbacks(sessionTimeout)
                        try {
                            listener?.onCanceled(tag(), AuthenticationFailureReason.CANCELED_BY_USER, errString)
                        } finally {
                            cancelAuthentication(listener)
                        }
                    }
                    return
                }

                else -> {
                    finishFailure(failureReason, errString)
                    return
                }
            }
            // A second attempt needs a fresh microphone recording.
            val canRetry = recording == null && allowsSoftwareRetry(biometricMethod.biometricType, code)
            if (canRetry && restartPredicate?.invoke(failureReason) == true) {
                if (failureReason != AuthenticationFailureReason.TIMEOUT) {
                    listener?.onFailure(tag(), failureReason, errString)
                }
                if (!callbackGate.canDispatch() || !isAuthenticationActive(listener)) return
                cancellationSignal?.cancel()
                ExecutorHelper.postDelayed({
                    authenticateInternal(
                        biometricCryptoObject,
                        listener,
                        restartPredicate,
                        sessionToken,
                        input
                    )
                }, skipTimeout.toLong())
            } else if (failureReason == AuthenticationFailureReason.AUTHENTICATION_FAILED ||
                failureReason == AuthenticationFailureReason.SENSOR_FAILED
            ) {
                readOwnedAuthStatus(dispatchBackground, dispatchMain,
                    { callbackGate.canDispatch() && isAuthenticationCurrent(listener) },
                    { resolveSoftwareFailureReason(failureReason, manager?.getLockoutError()) }
                ) { resolved ->
                    finishFailure(resolved.getOrDefault(failureReason), errString)
                }
            } else {
                finishFailure(failureReason, errString)
            }
        }

        private fun finishFailure(failureReason: AuthenticationFailureReason, errString: CharSequence?) {
            callbackGate.terminate(SoftwareBiometricTerminalState.FAILED) {
                timeoutHandler.removeCallbacks(sessionTimeout)
                try {
                    listener?.onTerminalFailure(tag(), failureReason, errString)
                } finally {
                    cancelAuthentication(listener)
                }
            }
        }

        override fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {
            val stepChanged = biometricMethod.biometricType == BiometricType.BIOMETRIC_FACE &&
                helpMsgId == AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ACQUIRED_GOOD
            if (!callbackGate.tryHelp(helpString, stepChanged = stepChanged)) return
            d("$name.onAuthenticationHelp: $helpMsgId-$helpString")
            listener?.onHelp(helpString)
        }

        override fun onAuthenticationSucceeded(result: AbstractSoftwareBiometricManager.AuthenticationResult?) {
            if (!callbackGate.canDispatch()) return
            d("$name.onAuthenticationSucceeded: $result; Crypto=${result?.cryptoObject}")
            try {
                val permitted = runCatching {
                    if (recording != null && !recording.isCurrent(runtime)) return@runCatching false
                    val capture = checkNotNull(runtime).captureTrust(microphone = recording != null)
                    AuthenticationTrustContext.permits(trustContextSnapshot, capture.profile, capture.trusted)
                }.getOrDefault(false)
                if (!permitted) {
                    finishFailure(AuthenticationFailureReason.INSUFFICIENT_TRUST,
                        context.getString(dev.skomlach.biometric.compat.R.string.biometriccompat_authentication_trust_required))
                    return
                }
                if (result?.cryptoObject != null &&
                    this@SoftwareBiometricModule.manager?.securityProfile?.supportsCryptoObject != true
                ) {
                    finishFailure(
                        AuthenticationFailureReason.CRYPTO_ERROR,
                        softwareBiometricHardwareBackedCryptoUnsupportedDescription(name)
                    )
                    return
                }
                callbackGate.terminate(SoftwareBiometricTerminalState.SUCCEEDED) {
                    onEnrollmentSucceeded()
                    listener?.onSuccess(tag(), result?.cryptoObject?.let {
                        BiometricCryptoObject(it.signature, it.cipher, it.mac)
                    })
                }
            } finally {
                timeoutHandler.removeCallbacks(sessionTimeout)
            }
        }

        override fun onAuthenticationFailed() {
            callbackGate.dispatch {
                d("$name.onAuthenticationFailed: ")
                listener?.onFailure(tag(), AuthenticationFailureReason.AUTHENTICATION_FAILED, null)
            }
        }
    }

}

