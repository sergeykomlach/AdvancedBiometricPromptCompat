@file:JvmName("AuthenticationUtils")

package dev.skomlach.biometric.compat.auth

import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.biometric.AuthenticationResultCallback
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.registerForAuthenticationResult as registerSystemAuthentication
import androidx.fragment.app.Fragment
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import java.util.concurrent.Executor

/**
 * Import-compatible AndroidX registration. Register unconditionally during initialization.
 * AndroidX owns the original request, crypto object, lifecycle and result dispatch.
 * Pass [BiometricAuthRequestData] explicitly for compat providers.
 */
@MainThread
fun ComponentActivity.registerForAuthenticationResult(
    resultCallback: AuthenticationResultCallback
): AuthenticationResultLauncher = registerSystemAuthentication(resultCallback)

/** AndroidX registration with caller-supplied callback dispatch. */
@MainThread
fun ComponentActivity.registerForAuthenticationResult(
    callbackExecutor: Executor,
    resultCallback: AuthenticationResultCallback
): AuthenticationResultLauncher = registerSystemAuthentication(callbackExecutor, resultCallback)

/** Register during Fragment initialization, including before attachment. */
@MainThread
fun Fragment.registerForAuthenticationResult(
    resultCallback: AuthenticationResultCallback
): AuthenticationResultLauncher = registerSystemAuthentication(resultCallback)

/** AndroidX registration scoped to this Fragment, with caller-supplied callback dispatch. */
@MainThread
fun Fragment.registerForAuthenticationResult(
    callbackExecutor: Executor,
    resultCallback: AuthenticationResultCallback
): AuthenticationResultLauncher = registerSystemAuthentication(callbackExecutor, resultCallback)

/** Opt into compat providers without interpreting a software match as an Android sensor class. */
@MainThread
fun ComponentActivity.registerForAuthenticationResult(
    request: BiometricAuthRequestData,
    onAttemptFailed: (BiometricType) -> Unit = {},
    resultCallback: (CompatAuthenticationResult) -> Unit
): RegisteredCompatAuthenticationLauncher = RegisteredCompatAuthenticationLauncher(
    registerForCompatAuthenticationResult(onAttemptFailed, resultCallback), request
) { this }

/** Resolve the host only at launch. Registration does not require an attached Fragment or view. */
@MainThread
fun Fragment.registerForAuthenticationResult(
    request: BiometricAuthRequestData,
    onAttemptFailed: (BiometricType) -> Unit = {},
    resultCallback: (CompatAuthenticationResult) -> Unit
): RegisteredCompatAuthenticationLauncher = RegisteredCompatAuthenticationLauncher(
    registerForCompatAuthenticationResult(onAttemptFailed, resultCallback), request
) { if (isAdded && isResumed && !isRemoving) activity else null }

/** A reusable registration for one compat request. The existing launcher owns cancellation and disposal. */
class RegisteredCompatAuthenticationLauncher internal constructor(
    private val launcher: CompatAuthenticationLauncher,
    private val request: BiometricAuthRequestData,
    private val currentHost: () -> ComponentActivity?
) {
    /** Returns false if the owner is not resumed, has been destroyed, or already has a pending launch. */
    @MainThread
    fun launch(
        setup: Boolean = false,
        configure: BiometricPromptCompat.Builder.() -> Unit = {}
    ): Boolean {
        val host = currentHost() ?: return false
        return launcher.launch(host, request, setup, configure)
    }

    @MainThread
    fun cancel() = launcher.cancel()
}
