package dev.skomlach.biometric.compat.auth

import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.fragment.app.Fragment
import dev.skomlach.biometric.compat.host.AuthenticationSession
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
    internal val registration = Any()
    internal var pendingBinding: PendingBinding? = null
    internal var slot: LauncherSlot? = null
    private val delegate get() = slot?.launcher
    internal fun isConnected() = !disposed && pendingBinding == null &&
        (slot == null || slot?.binding === registration)

    internal fun callbacks() = Listener(onResult, onAttemptFailed, onSystemError, onSupplementalResult)

    internal fun disconnect() {
        pendingBinding = null
        slot = null
        disposed = true
    }

    /** Supply a fresh prompt built for this host. A registered launcher must first reach ON_CREATE. */
    @MainThread
    fun launch(prompt: BiometricPromptCompat, setup: Boolean = false): Boolean =
        isConnected() && slot?.hasResult != true && (delegate?.launch(prompt, setup) ?: start(
            { if (setup) prompt.setupBiometric(it) else prompt.authenticate(it) },
            prompt::cancelAuthentication
        ))

    /** Check before consuming a one-time grant. A launch rechecks after any host callback. */
    @MainThread
    fun canLaunch(host: ComponentActivity): Boolean =
        isConnected() && slot?.hasResult != true && (delegate?.canLaunch(host) ?: (
            current == null && !host.isFinishing && !host.isDestroyed &&
                host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ))

    /** Interactive prompts use the private host. Caller-bound input stays in the caller window. */
    @MainThread
    fun launch(
        host: ComponentActivity,
        request: BiometricAuthRequestData = BiometricAuthRequestData(),
        setup: Boolean = false,
        configure: BiometricPromptCompat.Builder.() -> Unit = {}
    ): Boolean {
        if (!canLaunch(host)) return false
        delegate?.let { return it.launch(host, request, setup, configure) }
        val session = AuthenticationSession()
        return start({ callback ->
            session.launch(host, callback, setup) { activity ->
                activity.biometricPromptBuilder(request, configure)
            }
        }, cancel = session::cancel, cleanup = session::close)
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

    /** Before ON_CREATE, cancellation applies only to the operation retained for this registration. */
    @MainThread
    fun cancel() {
        if (pendingBinding != null) {
            pendingBinding = PendingBinding.CANCEL_REQUESTED
            return
        }
        slot?.let {
            if (isConnected()) it.cancel()
            return
        }
        val cancel = cancelCurrent ?: return
        // Keep ownership until the native terminal callback, after the process-wide gate is free.
        cancelCurrent = null
        cancel()
    }

    @MainThread
    fun dispose() {
        if (isConnected()) slot?.dispose()
        disconnect()
        cancel()
    }
}

/**
 * Register unconditionally in the same order on each Activity or Fragment instance.
 * A viewLifecycleOwner is intentionally view-bound and cancels when its view is destroyed.
 */
@MainThread
fun LifecycleOwner.registerForCompatAuthenticationResult(
    onAttemptFailed: (BiometricType) -> Unit = {},
    onResult: (CompatAuthenticationResult) -> Unit
): CompatAuthenticationLauncher {
    check(lifecycle.currentState != Lifecycle.State.DESTROYED)
    val launcher = CompatAuthenticationLauncher(onAttemptFailed, onResult = onResult)
    if (this is ComponentActivity || this is Fragment) {
        launcher.bindToOwner(this, this as androidx.lifecycle.ViewModelStoreOwner)
        return launcher
    }
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            launcher.dispose()
        }
    })
    return launcher
}
