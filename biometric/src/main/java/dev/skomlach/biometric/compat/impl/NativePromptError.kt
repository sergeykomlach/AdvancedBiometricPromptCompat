package dev.skomlach.biometric.compat.impl

import androidx.biometric.BiometricPrompt
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.readOwnedAuthStatusWithDeadline
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.atomic.AtomicBoolean

internal const val NATIVE_LOCKOUT_STATUS_TIMEOUT_MS = 2_000L

internal fun nativePromptLockoutTypes(code: Int, activeTypes: Set<BiometricType>): Set<BiometricType> =
    when (code) {
        BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> activeTypes
        else -> emptySet()
    }

internal fun awaitNativePromptLockout(
    keepHandoffOpen: () -> Unit,
    ownsAttempt: () -> Boolean,
    record: (canRecord: () -> Boolean) -> Unit,
    dispatchBackground: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
    dispatchMain: (Runnable) -> Unit = ExecutorHelper::post,
    scheduleDeadline: (Runnable) -> Unit = { ExecutorHelper.postDelayed(it, NATIVE_LOCKOUT_STATUS_TIMEOUT_MS) },
    removeDeadline: (Runnable) -> Unit = ExecutorHelper::removeCallbacks,
    onSettled: (Result<Unit>) -> Unit
) {
    if (!ownsAttempt()) return
    // AndroidX may remove its fragment before the lockout state can be recorded.
    keepHandoffOpen()
    val awaitingStatus = AtomicBoolean(true)
    fun canRecord() = awaitingStatus.get() && ownsAttempt()
    readOwnedAuthStatusWithDeadline(
        dispatchBackground, dispatchMain, scheduleDeadline, removeDeadline,
        ::canRecord, { record(::canRecord) }
    ) { result ->
        awaitingStatus.set(false)
        onSettled(result)
    }
}

/** All non-cancellation errors close the native branch through the normal completion policy. */
internal fun nativePromptFailureReason(code: Int): AuthenticationFailureReason =
    when (if (code < 1000) code else code % 1000) {
        BiometricPrompt.ERROR_NO_BIOMETRICS -> AuthenticationFailureReason.NO_BIOMETRICS_REGISTERED
        BiometricPrompt.ERROR_HW_NOT_PRESENT -> AuthenticationFailureReason.NO_HARDWARE
        BiometricPrompt.ERROR_HW_UNAVAILABLE, BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
        BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> AuthenticationFailureReason.HARDWARE_UNAVAILABLE
        BiometricPrompt.ERROR_UNABLE_TO_PROCESS -> AuthenticationFailureReason.AUTHENTICATION_FAILED
        BiometricPrompt.ERROR_NO_SPACE -> AuthenticationFailureReason.SENSOR_FAILED
        BiometricPrompt.ERROR_TIMEOUT -> AuthenticationFailureReason.TIMEOUT
        BiometricPrompt.ERROR_LOCKOUT -> AuthenticationFailureReason.LOCKED_OUT
        BiometricPrompt.ERROR_CANCELED -> AuthenticationFailureReason.CANCELED
        BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_NEGATIVE_BUTTON ->
            AuthenticationFailureReason.CANCELED_BY_USER
        else -> AuthenticationFailureReason.UNKNOWN
    }
