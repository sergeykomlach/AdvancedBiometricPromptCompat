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

import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import androidx.biometric.BiometricPrompt
import androidx.core.os.CancellationSignal
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.biometricErrorWithCodeDescription
import dev.skomlach.biometric.compat.engine.BiometricMethod
import dev.skomlach.biometric.compat.biometricStartAuthenticationDescription
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.core.interfaces.AuthenticationListener
import dev.skomlach.biometric.compat.engine.core.interfaces.RestartPredicate
import dev.skomlach.biometric.compat.engine.core.interfaces.onTerminalFailure
import dev.skomlach.biometric.compat.engine.core.ModuleFeedbackListener
import dev.skomlach.biometric.compat.engine.core.Core
import dev.skomlach.biometric.compat.engine.core.ModuleAuthenticationRequests
import dev.skomlach.biometric.compat.impl.awaitNativePromptLockout
import dev.skomlach.biometric.compat.impl.nativePromptFailureReason
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.biometric.compat.utils.BiometricLockoutFix
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl.e
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.storage.SharedPreferenceProvider.getPreferences
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

abstract class AbstractBiometricModule(val biometricMethod: BiometricMethod) : BiometricModule {
    companion object {
        private const val ENROLLED_PREF = "enrolled_"
        private val enrollmentStores = ConcurrentHashMap<Int, EnrollmentBaselineStore>()
        internal var DEBUG_MANAGERS = false
        private val myUserIdMethod: Method? by lazy {
            runCatching {
                UserHandle::class.java.getMethod("myUserId")
            }.getOrNull()
        }
    }


    private val tag: Int = biometricMethod.id
    private val preferences: SharedPreferences = getPreferences("BiometricCompat_AbstractModule")
    private val authenticationRequests by lazy { ModuleAuthenticationRequests(tag()) }
    // Cancellation runs on Main. Never wait for a module monitor held across an OEM call.
    @Volatile
    protected var originalCancellationSignal: CancellationSignal? = null
        set(value) = synchronized(authenticationRequests) { field = value }

    internal fun ownAuthenticationRequest(listener: AuthenticationListener?, signal: CancellationSignal?): AuthenticationListener =
        authenticationRequests.bind(listener, signal)

    /** A delayed OEM retry must retain the request that scheduled it. */
    internal fun isAuthenticationActive(listener: AuthenticationListener?): Boolean =
        (listener as? ModuleFeedbackListener)?.isAuthenticationActive() != false

    internal fun isAuthenticationCurrent(listener: AuthenticationListener?): Boolean =
        (listener as? ModuleFeedbackListener)?.isCurrentRequest() != false

    private enum class AttemptState { ACTIVE, RESOLVING_ERROR, FINISHED }

    // A manager error may need asynchronous lockout storage or a delayed retry. During that
    // interval no more SDK feedback is valid, but caller cancellation must still be delivered.
    @JvmSynthetic
    internal fun managerAttempt(listener: AuthenticationListener?, signal: CancellationSignal?): NativeAttempt {
        val attempt = NativeAttempt(listener, signal)
        val parent = originalCancellationSignal ?: return attempt
        // A caller can keep its canceled signal. Drop the link without replacing its
        // listener from inside cancel(), which would wait for this same callback.
        val cancel = AtomicReference(Runnable {
            try {
                signal?.cancel()
            } finally {
                ExecutorHelper.post {
                    try {
                        attempt.onCallerCanceled()
                    } finally {
                        synchronized(authenticationRequests) {
                            if (originalCancellationSignal === parent) {
                                originalCancellationSignal = null
                                authenticationRequests.release(listener)
                            }
                        }
                    }
                }
            }
        })
        parent.setOnCancelListener { cancel.getAndSet(null)?.run() }
        return attempt
    }

    @JvmSynthetic
    internal fun finishManagerRequest(
        listener: AuthenticationListener?,
        reason: AuthenticationFailureReason,
        message: CharSequence? = null
    ) {
        if (!isAuthenticationCurrent(listener)) return
        try {
            if (reason == AuthenticationFailureReason.CANCELED || reason == AuthenticationFailureReason.CANCELED_BY_USER) {
                listener?.onCanceled(tag(), reason, message)
            } else {
                listener?.onTerminalFailure(tag(), reason, message)
            }
        } finally {
            // Only this request has ended. A callback may already have started its replacement.
            (listener as? ModuleFeedbackListener)?.supersede()
            cancelAuthentication(listener)
        }
    }

    @JvmSynthetic
    internal fun shouldRetry(reason: AuthenticationFailureReason, predicate: RestartPredicate?): Boolean {
        if (predicate == null) return false
        return when (reason) {
            AuthenticationFailureReason.TIMEOUT, AuthenticationFailureReason.SENSOR_FAILED,
            AuthenticationFailureReason.AUTHENTICATION_FAILED ->
                runCatching { predicate.invoke(reason) }.onFailure { e(it) }.getOrDefault(false)
            else -> false
        }
    }

    /** A new callback owns each SDK invocation, including retries of the same Core request. */
    internal inner class NativeAttempt(
        private val listener: AuthenticationListener?,
        private val signal: CancellationSignal?
    ) {
        private val state = AtomicReference(AttemptState.ACTIVE)

        fun acceptsFeedback(): Boolean = state.get() == AttemptState.ACTIVE && isActive()
        private fun isActive() = signal?.isCanceled != true && isAuthenticationActive(listener)

        fun claimSuccess(): Boolean = isActive() && state.compareAndSet(AttemptState.ACTIVE, AttemptState.FINISHED)

        // The SDK can acknowledge cancellation after its signal was canceled.
        fun claimError(): Boolean = isAuthenticationCurrent(listener) &&
            state.compareAndSet(AttemptState.ACTIVE, AttemptState.FINISHED)

        fun onCallerCanceled() {
            if (state.getAndSet(AttemptState.FINISHED) != AttemptState.FINISHED) {
                finishManagerRequest(listener, AuthenticationFailureReason.CANCELED)
            }
        }

        /** FaceManager and FingerprintManager share codes 1..12. Translate SDK extensions at the adapter. */
        fun handleManagerError(
            code: Int,
            message: CharSequence?,
            predicate: RestartPredicate?,
            frameworkCode: Int = code,
            restart: () -> Unit
        ) {
            if (!isAuthenticationCurrent(listener) ||
                !state.compareAndSet(AttemptState.ACTIVE, AttemptState.RESOLVING_ERROR)
            ) return
            // Never truncate a vendor error into a lockout, cancellation or retry.
            val reason = if (frameworkCode in BiometricPrompt.ERROR_HW_UNAVAILABLE..BiometricPrompt.ERROR_HW_NOT_PRESENT)
                nativePromptFailureReason(frameworkCode) else AuthenticationFailureReason.UNKNOWN
            val canceled = reason == AuthenticationFailureReason.CANCELED ||
                reason == AuthenticationFailureReason.CANCELED_BY_USER
            val description = message ?: if (canceled) null else authenticationErrorWithCodeDescription(code)
            fun finish() {
                if (!state.compareAndSet(AttemptState.RESOLVING_ERROR, AttemptState.FINISHED)) return
                if (isActive()) finishManagerRequest(listener, reason, description)
                else finishManagerRequest(listener, AuthenticationFailureReason.CANCELED)
            }
            if (!isActive()) {
                ExecutorHelper.post { finish() }
                return
            }
            val permanent = frameworkCode == BiometricPrompt.ERROR_LOCKOUT_PERMANENT
            if (permanent || reason == AuthenticationFailureReason.LOCKED_OUT) {
                awaitNativePromptLockout(
                    keepHandoffOpen = {},
                    // A canceled current request still owns its final callback, never a lockout write.
                    ownsAttempt = { state.get() == AttemptState.RESOLVING_ERROR && isAuthenticationCurrent(listener) },
                    record = { pending ->
                        val canRecord = { pending() && isActive() }
                        val type = biometricMethod.biometricType
                        if (permanent) BiometricErrorLockoutPermanentFix.setBiometricSensorPermanentlyLocked(type, canRecord)
                        else if (canRecord() && !isLockOut) BiometricLockoutFix.lockout(type, canRecord)
                    }
                ) { result ->
                    result.onFailure { e(it) }
                    finish()
                }
                return
            }
            val delay = context.resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
            if (!handleRetry(reason, description, predicate, delay, { signal?.cancel() }, restart)) finish()
        }

        /** Both SDK and bound-service attempts retry only a recoverable failure. */
        fun handleRetry(
            reason: AuthenticationFailureReason,
            message: CharSequence?,
            predicate: RestartPredicate?,
            delayMs: Long,
            stop: () -> Unit,
            restart: () -> Unit
        ): Boolean {
            if (!isActive() || !shouldRetry(reason, predicate)) return false
            scheduleRetry(reason, message, delayMs, stop, restart)
            return true
        }

        private fun scheduleRetry(
            reason: AuthenticationFailureReason,
            message: CharSequence?,
            delayMs: Long,
            stop: () -> Unit,
            restart: () -> Unit
        ) {
            if (!isActive()) return
            if (reason != AuthenticationFailureReason.TIMEOUT) listener?.onFailure(tag(), reason, message)
            if (!isActive()) return
            stop()
            ExecutorHelper.postDelayed({
                if (isAuthenticationActive(listener)) restart()
            }, delayMs)
        }
    }

    internal fun cancelAuthentication(listener: AuthenticationListener?) {
        val request = listener as? ModuleFeedbackListener
        if (request != null) request.cancelAuthentication() else Core.cancelAuthentication(this)
    }

    internal fun postCancelTask(listener: AuthenticationListener?, runnable: Runnable) {
        val request = listener as? ModuleFeedbackListener
        if (request != null) request.postCancelTask(runnable) else postCancelTask(runnable)
    }
    val name: String
        get() = javaClass.simpleName
    val context = AndroidContext.appContext
    var bundle: Bundle? = null
    override val isUserAuthCanByUsedWithCrypto: Boolean
        get() = false
    @Deprecated("Use attempt ownership instead of wall-clock callback filtering")
    protected val authCallTimestamp = AtomicLong(0)

    private var cancelTask: Runnable? = null

    @Throws(Throwable::class)
    fun finalize() {
        cancelTask?.let {
            ExecutorHelper.removeCallbacks(it)
        }
    }

    protected fun postCancelTask(runnable: Runnable?) {
        cancelTask?.let {
            ExecutorHelper.removeCallbacks(it)
        }
        cancelTask = runnable
        ExecutorHelper.postDelayed(runnable ?: return, 2000)
    }

    protected fun getUserId(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                myUserIdMethod?.invoke(null) as? Int ?: 0
            } else {
                0
            }
        } catch (ignore: Throwable) {
            0
        }
    }

    protected fun lockout() {
        if (!isLockOut) {
            BiometricLockoutFix.lockout(biometricMethod.biometricType)
        }
    }

    protected fun startAuthenticationFailureDescription(): String {
        return biometricStartAuthenticationDescription()
    }

    protected fun authenticationErrorWithCodeDescription(errorCode: Int): String {
        return biometricErrorWithCodeDescription(errorCode)
    }

    override fun tag(): Int {
        return tag
    }

    override val isLockOut: Boolean
        get() {
            return BiometricLockoutFix.isLockOut(biometricMethod.biometricType)
        }

    abstract fun getManagers(): Set<Any>

    // Legacy external modules retain their contract through an isolated compatibility reader.
    internal open fun createEnrollmentReader(): () -> EnrollmentSnapshot =
        { LegacyEnrollmentReader.read(getManagers()) }

    private val enrollmentTracker by lazy {
        createEnrollmentReader().let { reader ->
            val prefs = preferences
            val key = "enrolled_v2_" + tag()
            val store = enrollmentStores.getOrPut(tag()) {
                EnrollmentBaselineStore(
                    readValue = {
                        if (prefs.contains(key)) decodeEnrollmentBaseline(prefs.getString(key, null)) else null
                    },
                    commitValue = { prefs.edit().putString(key, encodeEnrollmentBaseline(it)).commit() }
                )
            }
            EnrollmentChangeTracker(
                readSnapshot = reader,
                readBaseline = store::read,
                readLegacyBaseline = { prefs.getStringSet(ENROLLED_PREF + tag(), null)?.toSet() },
                writeBaseline = store::write,
                onError = { if (DEBUG_MANAGERS) e(it, "Hardware enrollment snapshot unavailable") }
            )
        }
    }

    @Deprecated("Enumeration may be unavailable; use system key invalidation for hardware protection")
    override val isBiometricEnrollChanged: Boolean
        get() = when (enrollmentTracker.check()) {
            EnrollmentChange.CHANGED -> true
            EnrollmentChange.UNCHANGED -> false
            EnrollmentChange.UNAVAILABLE, EnrollmentChange.UNSUPPORTED -> enrollmentTracker.lastConfirmedChange
        }

    open fun updateBiometricEnrollChanged() {
        updateBiometricEnrollChanged { true }
    }

    internal open fun updateBiometricEnrollChanged(isActive: () -> Boolean) {
        enrollmentTracker.acknowledge(isActive)
    }

    @Deprecated("Use the request restart predicate for all retries, including timeouts")
    protected fun restartCauseTimeout(reason: AuthenticationFailureReason?): Boolean {
        return reason == AuthenticationFailureReason.TIMEOUT
    }
}
