package dev.skomlach.biometric.compat.auth

import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.SupplementalBiometricResult

/** One owner per launcher. A custom fallback is a selection, never a success. */
sealed interface CompatAuthenticationResult {
    data class Success(val results: Set<AuthenticationResult>) : CompatAuthenticationResult
    data class Error(val results: Set<AuthenticationResult>) : CompatAuthenticationResult
    data class Canceled(val results: Set<AuthenticationResult>) : CompatAuthenticationResult
    data class CustomFallbackSelected(val index: Int) : CompatAuthenticationResult
}

/** Main-thread launcher shared by the Lifecycle and Compose adapters. */
class CompatAuthenticationLauncher(
    private val onAttemptFailed: (BiometricType) -> Unit = {},
    private val onSystemError: (Int, CharSequence) -> Unit = { _, _ -> },
    private val onSupplementalResult: (SupplementalBiometricResult) -> Unit = {},
    private val onResult: (CompatAuthenticationResult) -> Unit
) {
    private var current: BiometricPromptCompat.AuthenticationCallback? = null
    private var cancelCurrent: (() -> Unit)? = null
    private var disposed = false

    /** Supply a fresh prompt built for this host. Returns false if disposed or already busy. */
    @MainThread
    fun launch(prompt: BiometricPromptCompat, setup: Boolean = false): Boolean =
        start({ if (setup) prompt.setupBiometric(it) else prompt.authenticate(it) }, prompt::cancelAuthentication)

    /** Check before consuming a one-time grant. A launch rechecks after any host callback. */
    @MainThread
    fun canLaunch(host: ComponentActivity): Boolean =
        !disposed && current == null && !host.isFinishing && !host.isDestroyed &&
            host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    /** Use the current FragmentActivity when available. A plain ComponentActivity delegates
     * to a private host. Configure views against that host, never against a previous Activity. */
    @MainThread
    fun launch(
        host: ComponentActivity,
        request: BiometricAuthRequestData = BiometricAuthRequestData(),
        setup: Boolean = false,
        configure: BiometricPromptCompat.Builder.() -> Unit = {}
    ): Boolean {
        if (!canLaunch(host)) return false
        val handoff = if (host is FragmentActivity) null else CompatPromptHandoff()
        var started: BiometricPromptCompat? = null
        return start({ callback ->
            fun show(activity: FragmentActivity) {
                val prompt = activity.biometricPrompt(request, configure)
                // Configuration is application code and may synchronously cancel this launch.
                if (current !== callback) return
                if (cancelCurrent == null || activity.isFinishing || activity.isDestroyed) {
                    callback.onCanceled(emptySet())
                    return
                }
                started = prompt
                handoff?.bind(prompt)
                if (setup) prompt.setupBiometric(callback) else prompt.authenticate(callback)
            }
            if (host is FragmentActivity) show(host) else checkNotNull(handoff).open(host, callback, ::show)
        }, cancel = {
            if (handoff != null) handoff.cancel() else started?.cancelAuthentication()
        }, cleanup = { handoff?.close() })
    }

    internal fun start(
        begin: (BiometricPromptCompat.AuthenticationCallback) -> Unit,
        cancel: () -> Unit,
        cleanup: () -> Unit = {}
    ): Boolean {
        if (disposed || current != null) return false
        val callback = object : BiometricPromptCompat.AuthenticationCallback() {
            private fun acceptingEvents() = current === this && cancelCurrent != null && !disposed

            private fun finish(result: CompatAuthenticationResult) {
                if (current !== this) return
                val canceled = cancelCurrent == null
                current = null
                cancelCurrent = null
                cleanup()
                if (!disposed) onResult(
                    if (canceled && result !is CompatAuthenticationResult.Canceled)
                        CompatAuthenticationResult.Canceled(emptySet())
                    else result
                )
            }

            override fun onSucceeded(confirmed: Set<AuthenticationResult>) {
                super.onSucceeded(confirmed)
                finish(CompatAuthenticationResult.Success(confirmed))
            }

            override fun onFailed(canceled: Set<AuthenticationResult>) =
                finish(CompatAuthenticationResult.Error(canceled))

            override fun onCanceled(canceled: Set<AuthenticationResult>) =
                finish(CompatAuthenticationResult.Canceled(canceled))

            override fun onCustomFallbackSelected(optionIndex: Int) =
                finish(CompatAuthenticationResult.CustomFallbackSelected(optionIndex))

            override fun onAuthAttemptFailed(type: BiometricType) {
                if (acceptingEvents()) onAttemptFailed(type)
            }

            override fun onSystemPromptError(code: Int, message: CharSequence) {
                if (acceptingEvents()) onSystemError(code, message)
            }

            override fun onSupplementalResult(result: SupplementalBiometricResult) {
                if (acceptingEvents()) this@CompatAuthenticationLauncher.onSupplementalResult(result)
            }

            override fun onUIClosed() {
                // The core releases ownership before close, even if no result preceded it.
                if (current === this) onCanceled(emptySet())
            }
        }
        current = callback
        cancelCurrent = cancel
        try {
            begin(callback)
        } catch (failure: Throwable) {
            if (current === callback) {
                current = null
                cancelCurrent = null
                cleanup()
            }
            throw failure
        }
        return true
    }

    @MainThread
    fun cancel() {
        val cancel = cancelCurrent ?: return
        // Keep ownership until the native terminal callback, after the process-wide gate is free.
        cancelCurrent = null
        cancel()
    }

    @MainThread
    fun dispose() {
        disposed = true
        cancel()
    }
}

/** Register against the Fragment viewLifecycleOwner when the result updates its views. */
@MainThread
fun LifecycleOwner.registerForCompatAuthenticationResult(
    onAttemptFailed: (BiometricType) -> Unit = {},
    onResult: (CompatAuthenticationResult) -> Unit
): CompatAuthenticationLauncher {
    check(lifecycle.currentState != Lifecycle.State.DESTROYED)
    val launcher = CompatAuthenticationLauncher(onAttemptFailed, onResult = onResult)
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            launcher.dispose()
        }
    })
    return launcher
}
