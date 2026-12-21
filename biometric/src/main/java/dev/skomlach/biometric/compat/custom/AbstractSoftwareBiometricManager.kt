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

package dev.skomlach.biometric.compat.custom

import dev.skomlach.common.network.TrustedTimeProvider
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.content.SharedPreferences
import androidx.annotation.RestrictTo
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import dev.skomlach.common.storage.editProtected
import dev.skomlach.common.storage.runProtectedStorageMaintenance
import dev.skomlach.common.logging.LogCat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import java.security.Signature
import java.util.Collections
import java.util.IdentityHashMap
import javax.crypto.Cipher
import javax.crypto.Mac

abstract class AbstractSoftwareBiometricManager {
    companion object {
        const val CUSTOM_BIOMETRIC_ACQUIRED_GOOD = 0
        const val CUSTOM_BIOMETRIC_ACQUIRED_IMAGER_DIRTY = 3
        const val CUSTOM_BIOMETRIC_ACQUIRED_INSUFFICIENT = 2
        const val CUSTOM_BIOMETRIC_ACQUIRED_PARTIAL = 1
        const val CUSTOM_BIOMETRIC_ACQUIRED_TOO_FAST = 5
        const val CUSTOM_BIOMETRIC_ACQUIRED_TOO_SLOW = 4
        const val CUSTOM_BIOMETRIC_ERROR_CANCELED = 5
        const val CUSTOM_BIOMETRIC_ERROR_HW_NOT_PRESENT = 12
        const val CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE = 1
        const val CUSTOM_BIOMETRIC_ERROR_LOCKOUT = 7
        const val CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT = 9
        const val CUSTOM_BIOMETRIC_ERROR_NO_BIOMETRIC = 11
        const val CUSTOM_BIOMETRIC_ERROR_NO_PERMISSIONS = 13
        const val CUSTOM_BIOMETRIC_ERROR_NO_SPACE = 4
        const val CUSTOM_BIOMETRIC_ERROR_TIMEOUT = 3
        const val CUSTOM_BIOMETRIC_ERROR_UNABLE_TO_PROCESS = 2
        const val CUSTOM_BIOMETRIC_ERROR_USER_CANCELED = 10
        const val CUSTOM_BIOMETRIC_ERROR_VENDOR = 8
        const val CUSTOM_BIOMETRIC_ERROR_NOT_MATCHED = 14

        const val PRIORITY_BELOW_SYSTEM_HARDWARE =
            BiometricModule.PRIORITY_BELOW_SYSTEM_HARDWARE
        const val PRIORITY_SYSTEM_HARDWARE =
            BiometricModule.PRIORITY_SYSTEM_HARDWARE
        const val PRIORITY_ABOVE_SYSTEM_HARDWARE =
            BiometricModule.PRIORITY_ABOVE_SYSTEM_HARDWARE

        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_END_TIMESTAMP = "lockout_end_timestamp"
        private const val KEY_PERMANENT_LOCKOUT_COUNT = "permanent_lockout_count"
        private const val KEY_PERMANENT_STAMP = "permanent_lockout_stamp"
        private const val KEY_FAILURE_AFTER_RESET = "failure_after_credential_reset"
        private class Reset(val isActive: () -> Boolean, val preserveTemporary: Boolean, val operationId: String?)
        private val durableReset = ThreadLocal<Reset>()
        private val pendingCleanup = Collections.synchronizedSet(
            Collections.newSetFromMap(IdentityHashMap<SharedPreferences, Boolean>())
        )

        private fun clearExpiredLockout(prefs: SharedPreferences, deadline: Long, duration: Long) {
            if (!pendingCleanup.add(prefs)) return
            ExecutorHelper.startOnBackground {
                synchronized(prefs) {
                    try {
                        // A failure or a replacement timer can arrive after the status read.
                        val current = prefs.getLong(KEY_LOCKOUT_END_TIMESTAMP, 0L)
                        if (current == deadline && !TrustedTimeProvider.timerActive(
                                prefs, KEY_LOCKOUT_END_TIMESTAMP, current, duration
                            )) {
                            prefs.editProtected {
                                remove(KEY_LOCKOUT_END_TIMESTAMP).remove("$KEY_LOCKOUT_END_TIMESTAMP.timer")
                                remove(KEY_FAILED_ATTEMPTS)
                            }
                        }
                    } finally {
                        pendingCleanup.remove(prefs)
                    }
                }
            }
        }
    }

    open val priority: Int = PRIORITY_BELOW_SYSTEM_HARDWARE

    /**
     * Software biometrics cannot unlock Android Keystore auth-per-use keys.
     * Providers must opt in only if they can cryptographically bind success to the supplied object.
     */
    open val supportsCryptoObject: Boolean = false

    /**
     * Security metadata used by common routing and success-delivery policy.
     * Legacy providers receive a conservative non-cryptographic profile.
     */
    open val securityProfile: SoftwareBiometricSecurityProfile
        get() = SoftwareBiometricSecurityProfile.conservativeDefault(biometricType)

    /** True only when the provider has bound this authentication to its trusted capture source. */
    open val trustedCaptureForAuthentication: Boolean = false

    /** A staged provider filters uncommitted IDs out of all enrollment and matching reads. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    open val supportsStagedEnrollment: Boolean = false

    /** Require fresh system screen-lock confirmation before an enrollment controlled by the library. */
    @androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
    open fun requiresDeviceCredentialForEnrollment(): Boolean = false

    protected fun enrollmentCredentialAuthorization(request: Bundle?): (() -> Boolean)? =
        dev.skomlach.biometric.compat.EnrollmentCredentialProof.authorization(request)

    protected fun permitsCaptureForRequest(
        request: Bundle?, profile: SoftwareBiometricSecurityProfile, trustedCapture: Boolean
    ): Boolean = dev.skomlach.biometric.compat.AuthenticationTrustContext.permits(request, profile, trustedCapture)

    protected data class LockoutPolicy(
        val maxFailedAttemptsBeforeLockout: Int,
        val maxTemporaryLockoutsBeforePermanent: Int,
        val lockoutDurationMs: Long
    )

    abstract fun getTimeoutMessage(): CharSequence?
    abstract fun resetLockOut()
    abstract fun resetPermanentLockOut()

    internal fun resetPermanentLockOutDurably(
        isActive: () -> Boolean, preserveTemporary: Boolean, operationId: String? = null
    ) {
        val previous = durableReset.get()
        durableReset.set(Reset(isActive, preserveTemporary, operationId))
        try {
            resetPermanentLockOut()
        } finally {
            if (previous == null) durableReset.remove() else durableReset.set(previous)
        }
    }
    abstract fun getPermissions(): List<String>

    /** Called on the main thread by the library. Dispatch blocking work before returning. */
    open fun prepareForAuthentication(
        callback: PreparationCallback
    ) {
        callback.onPrepared()
    }

    open fun getLockoutError(): Int? = null

    open fun isLockedOut(): Boolean = getLockoutError() != null

    protected fun resetTemporaryLockoutState(prefs: SharedPreferences): Unit = synchronized(prefs) {
        runProtectedStorageMaintenance({ LogCat.logException(it) }) {
            prefs.editProtected {
                remove(KEY_LOCKOUT_END_TIMESTAMP).remove("$KEY_LOCKOUT_END_TIMESTAMP.timer")
                remove(KEY_FAILED_ATTEMPTS)
            }
        }
    }

    protected fun resetPermanentLockoutState(prefs: SharedPreferences): Unit = synchronized(prefs) {
        val reset = durableReset.get()
        if (reset?.isActive?.invoke() == false) return@synchronized
        runProtectedStorageMaintenance({
            if (reset != null) throw it
            LogCat.logException(it)
        }) {
            val resetId = reset?.operationId
            if (resetId != null && prefs.getString(KEY_FAILURE_AFTER_RESET, null) == resetId) {
                return@runProtectedStorageMaintenance
            }
            prefs.editProtected {
                remove(KEY_FAILURE_AFTER_RESET)
                remove(KEY_FAILED_ATTEMPTS)
                if (reset?.preserveTemporary != true) {
                    remove(KEY_LOCKOUT_END_TIMESTAMP).remove("$KEY_LOCKOUT_END_TIMESTAMP.timer")
                }
                remove(KEY_PERMANENT_LOCKOUT_COUNT)
                remove(KEY_PERMANENT_STAMP)
            }
        }
    }

    protected fun getStoredLockoutError(
        prefs: SharedPreferences,
        policy: LockoutPolicy
    ): Int? {
        return try {
            synchronized(prefs) { readStoredLockoutError(prefs, policy) }
        } catch (error: ProtectedStorageUnavailableException) {
            LogCat.logException(error)
            CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE
        }
    }

    private fun credentialResetApplies(prefs: SharedPreferences, count: Int, policy: LockoutPolicy) =
        count >= policy.maxTemporaryLockoutsBeforePermanent &&
            BiometricErrorLockoutPermanentFix.hasNewerCredential(prefs.getString(KEY_PERMANENT_STAMP, null))

    private fun readStoredLockoutError(prefs: SharedPreferences, policy: LockoutPolicy): Int? {
        val count = prefs.getInt(KEY_PERMANENT_LOCKOUT_COUNT, 0)
        if (count >= policy.maxTemporaryLockoutsBeforePermanent) {
            if (!credentialResetApplies(prefs, count, policy)) return CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
            val stamp = prefs.getString(KEY_PERMANENT_STAMP, null)
            ExecutorHelper.startOnBackground {
                synchronized(prefs) {
                    if (stamp != null && prefs.getString(KEY_PERMANENT_STAMP, null) == stamp) {
                        resetPermanentLockoutState(prefs)
                    }
                }
            }
            return null
        }

        val lockoutEndTime = prefs.getLong(KEY_LOCKOUT_END_TIMESTAMP, 0)
        if (TrustedTimeProvider.timerActive(prefs, KEY_LOCKOUT_END_TIMESTAMP, lockoutEndTime, policy.lockoutDurationMs)) {
            return CUSTOM_BIOMETRIC_ERROR_LOCKOUT
        }
        // Do not re-arm an expired entry on the next boot or process restart.
        if (lockoutEndTime != 0L) clearExpiredLockout(prefs, lockoutEndTime, policy.lockoutDurationMs)
        return null
    }

    protected fun recordFailedAttempt(
        prefs: SharedPreferences,
        policy: LockoutPolicy
    ) {
        recordFailedAttemptAndGetLockout(prefs, policy)
    }

    /** Return the outcome of this commit without having to rediscover the sensor or reread storage. */
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    protected fun recordFailedAttemptAndGetLockout(
        prefs: SharedPreferences,
        policy: LockoutPolicy
    ): Int? = synchronized(prefs) {
        var permanentLockoutCount = prefs.getInt(KEY_PERMANENT_LOCKOUT_COUNT, 0)
        val reset = credentialResetApplies(prefs, permanentLockoutCount, policy)
        if (reset) permanentLockoutCount = 0
        val lockoutEnd = if (reset) 0L else prefs.getLong(KEY_LOCKOUT_END_TIMESTAMP, 0L)
        val active = TrustedTimeProvider.timerActive(prefs, KEY_LOCKOUT_END_TIMESTAMP, lockoutEnd, policy.lockoutDurationMs)
        val expired = lockoutEnd != 0L && !active
        var failedAttempts = if (reset || expired) 1 else prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val reachedLimit = failedAttempts >= policy.maxFailedAttemptsBeforeLockout

        prefs.editProtected {
            BiometricErrorLockoutPermanentFix.pendingResetId?.let { putString(KEY_FAILURE_AFTER_RESET, it) }
            if (expired || reset) remove(KEY_LOCKOUT_END_TIMESTAMP).remove("$KEY_LOCKOUT_END_TIMESTAMP.timer")
            if (reset) remove(KEY_PERMANENT_LOCKOUT_COUNT)
            if (reachedLimit) {
                permanentLockoutCount++
                failedAttempts = 0
                if (permanentLockoutCount < policy.maxTemporaryLockoutsBeforePermanent) {
                    TrustedTimeProvider.putTimer(this, KEY_LOCKOUT_END_TIMESTAMP, policy.lockoutDurationMs)
                }
                putInt(KEY_PERMANENT_LOCKOUT_COUNT, permanentLockoutCount)
            }
            putInt(KEY_FAILED_ATTEMPTS, failedAttempts)
            if (permanentLockoutCount >= policy.maxTemporaryLockoutsBeforePermanent) {
                putString(KEY_PERMANENT_STAMP, BiometricErrorLockoutPermanentFix.failureStamp())
            } else if (reset) remove(KEY_PERMANENT_STAMP)
        }
        when {
            permanentLockoutCount >= policy.maxTemporaryLockoutsBeforePermanent -> CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
            reachedLimit || active -> CUSTOM_BIOMETRIC_ERROR_LOCKOUT
            else -> null
        }
    }

    protected fun forceLockout(
        prefs: SharedPreferences,
        policy: LockoutPolicy
    ): Unit = synchronized(prefs) {
        val previous = prefs.getInt(KEY_PERMANENT_LOCKOUT_COUNT, 0)
        val permanentLockoutCount = if (credentialResetApplies(prefs, previous, policy)) 1 else previous + 1
        prefs.editProtected {
            BiometricErrorLockoutPermanentFix.pendingResetId?.let { putString(KEY_FAILURE_AFTER_RESET, it) }
            putInt(KEY_FAILED_ATTEMPTS, 0)
            if (permanentLockoutCount < policy.maxTemporaryLockoutsBeforePermanent) {
                remove(KEY_PERMANENT_STAMP)
                TrustedTimeProvider.putTimer(this, KEY_LOCKOUT_END_TIMESTAMP, policy.lockoutDurationMs)
            } else {
                putString(KEY_PERMANENT_STAMP, BiometricErrorLockoutPermanentFix.failureStamp())
                remove(KEY_LOCKOUT_END_TIMESTAMP).remove("$KEY_LOCKOUT_END_TIMESTAMP.timer")
            }
            putInt(KEY_PERMANENT_LOCKOUT_COUNT, permanentLockoutCount)
        }
    }

    abstract val biometricType: BiometricType
    abstract fun isHardwareDetected(): Boolean
    abstract fun hasEnrolledBiometric(): Boolean

    abstract fun getManagers(): Set<Any>

    abstract fun remove(extra: Bundle?)
    abstract fun getEnrollBundle(name: String? = null): Bundle

    abstract fun getEnrolls(): Collection<String>

    /**
     * Return all persisted enrollment IDs, or Unavailable if they cannot be read completely.
     * Permission denial, a disconnected sensor, or an uninitialized engine must not mean empty.
     * The default keeps the legacy discovery path for providers compiled against the old API.
     */
    open fun getEnrollmentSnapshot(): SoftwareBiometricEnrollment = SoftwareBiometricEnrollment.Unsupported

    abstract fun authenticate(
        crypto: CryptoObject?,
        flags: Int,
        cancel: CancellationSignal?,
        callback: AuthenticationCallback?,
        handler: Handler?,
        extra: Bundle?
    )

    abstract class AuthenticationCallback {
        open fun onAuthenticationError(errMsgId: Int, errString: CharSequence?) {}
        open fun onAuthenticationHelp(helpMsgId: Int, helpString: CharSequence?) {}
        open fun onAuthenticationSucceeded(result: AuthenticationResult?) {}
        open fun onAuthenticationFailed() {}
        open fun onAuthenticationCancelled() {}
    }

    abstract class PreparationCallback {
        /**
         * Requests a bounded wait for system UI and registers cleanup owned by this attempt.
         * A false result means the provider must finish without requesting user interaction.
         * [cancel] must return promptly and affect only this request.
         */
        @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
        open fun onAwaitingUserAction(timeoutMillis: Long, cancel: Runnable): Boolean = true

        open fun onPrepared() {}
        open fun onPreparationError(errMsgId: Int, errString: CharSequence?) {}
        open fun onPreparationCanceled() {}
    }

    class AuthenticationResult(val cryptoObject: CryptoObject?)

    class CryptoObject {
        val signature: Signature?
        val cipher: Cipher?
        val mac: Mac?

        constructor(signature: Signature?) {
            this.signature = signature
            cipher = null
            mac = null
        }

        constructor(cipher: Cipher?) {
            this.cipher = cipher
            signature = null
            mac = null
        }

        constructor(mac: Mac?) {
            this.mac = mac
            cipher = null
            signature = null
        }
    }
}
