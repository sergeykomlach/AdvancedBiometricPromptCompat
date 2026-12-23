package dev.skomlach.biometric.compat

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

// The inner stage callback becomes invalid during release. Hold the client instead.
internal fun dispatchStatusFailure(
    client: BiometricPromptCompat.AuthenticationCallback,
    completion: AuthFlowCompletion?,
    failure: Set<AuthenticationResult>,
    finishFlow: () -> Boolean
) {
    val dispatch = { client.onFailed(failure) }
    if (completion != null) completion.finish(dispatch)
    else dispatchAfterFlowFinished(finishFlow, dispatch)
}

internal data class EnrollmentAcknowledgements<M : Any>(
    val systemPrompt: Boolean = false,
    private val confirmed: Map<BiometricType, M> = emptyMap()
) {
    val modules = confirmed.values.toSet()

    // An already enrolled type can satisfy ALL without participating in this operation.
    fun completedFactors(
        delivered: Set<AuthenticationResult>,
        credential: Boolean,
        provider: (M) -> BiometricProviderType
    ): Set<AuthenticationResult> = delivered.mapTo(LinkedHashSet()) { factor ->
        factor.completedFactor(credential) { type -> confirmed[type]?.let(provider) }
    }
}

/** System prompts return an untyped result. Typed successes identify individual legacy modules. */
internal fun <M : Any> enrollmentAcknowledgements(
    results: Set<AuthenticationResult>,
    credential: Boolean,
    enrolledThisRun: Set<BiometricType>?,
    moduleFor: (BiometricType) -> M?
): EnrollmentAcknowledgements<M> {
    if (credential) return EnrollmentAcknowledgements()
    val modules = LinkedHashMap<BiometricType, M>()
    var systemPrompt = false
    for (result in results) {
        val type = result.type ?: continue
        if (result.reason != null || enrolledThisRun != null && type !in enrolledThisRun) continue
        if (type == BiometricType.BIOMETRIC_ANY) systemPrompt = true
        else moduleFor(type)?.let { modules[type] = it }
    }
    return EnrollmentAcknowledgements(systemPrompt, modules)
}

/** One public open/close pair may contain several biometric stages separated by a PIN prompt. */
internal class AuthFlowUi(private val opened: AtomicBoolean, private val dismiss: () -> Unit) {
    private var notificationsStarted = false

    fun openStage(notificationsEnabled: Boolean, show: () -> Unit): Boolean {
        val first = opened.compareAndSet(false, true)
        if (notificationsEnabled && !notificationsStarted) {
            notificationsStarted = true
            show()
        }
        return first
    }

    fun dismissNotifications() {
        if (!notificationsStarted) return
        notificationsStarted = false
        dismiss()
    }
}

/** Lets cancellation retire a queued start, including while Main installs its flow owner. */
internal class AuthStartup(private val dispatch: (() -> Unit) -> Unit) {
    private val cancellationVersion = AtomicLong()

    fun submit(onCanceled: () -> Unit, start: (isCanceled: () -> Boolean) -> Unit) {
        val version = cancellationVersion.get()
        val isCanceled = { cancellationVersion.get() != version }
        dispatch { if (isCanceled()) onCanceled() else start(isCanceled) }
    }

    fun cancelQueued() {
        cancellationVersion.incrementAndGet()
    }
}

/** Cancellation and publication compete at the final commit check, before the marker is renamed. */
internal class EnrollmentPublication : DefaultLifecycleObserver {
    private enum class State { PENDING, CANCELED, EXPIRED, CLAIMED }

    private val state = AtomicReference(State.PENDING)
    private var host: LifecycleOwner? = null
    val isCanceled: Boolean get() = state.get() == State.CANCELED

    fun cancel(): Boolean = state.compareAndSet(State.PENDING, State.CANCELED)
    fun expire() { state.compareAndSet(State.PENDING, State.EXPIRED) }
    fun claim(): Boolean = state.compareAndSet(State.PENDING, State.CLAIMED)

    // This observer outlives prompt UI cleanup and only guards publication of a pending result.
    fun observeHost(owner: LifecycleOwner) {
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            cancel()
            return
        }
        host = owner
        owner.lifecycle.addObserver(this)
    }

    override fun onStop(owner: LifecycleOwner) { cancel() }

    override fun onDestroy(owner: LifecycleOwner) {
        cancel()
        stopObserving()
    }

    fun stopObserving() {
        host?.lifecycle?.removeObserver(this)
        host = null
    }
}

/** Coalesces terminal/UI-close events and completes cleanup before any client callback. */
internal class AuthFlowCompletion(
    private val post: (() -> Unit) -> Unit,
    private val ownsFlow: () -> Boolean,
    private val cleanup: () -> Unit,
    private val release: () -> Boolean,
    private val onClosed: () -> Unit,
    private val enrollmentPublication: EnrollmentPublication? = null,
    private val afterCleanup: ((() -> Unit) -> Unit) = { it() },
    private val scheduleCleanupDeadline: ((Runnable) -> Unit)? = null,
    private val removeCleanupDeadline: (Runnable) -> Unit = {},
    private val onCleanupTimeout: () -> Unit = {}
) {
    private var queued = false
    private var completed = false
    private var terminal: (() -> Unit)? = null

    @Synchronized
    fun isFinishing(): Boolean = queued || completed

    fun cancelPendingEnrollment(): Boolean = ownsFlow() && enrollmentPublication?.cancel() == true

    @Synchronized
    fun finish(callback: (() -> Unit)? = null) {
        if (completed) return
        if (terminal == null) terminal = callback
        if (queued) return
        queued = true
        post {
            val dispatch = synchronized(this) {
                completed = true
                terminal.also { terminal = null }
            }
            if (ownsFlow()) {
                try {
                    cleanup()
                } finally {
                    val settle = AtomicReference<((Boolean) -> Unit)?>()
                    val deadline = Runnable { settle.getAndSet(null)?.invoke(true) }
                    settle.set { timedOut ->
                        if (timedOut) {
                            enrollmentPublication?.expire()
                            onCleanupTimeout()
                        } else {
                            removeCleanupDeadline(deadline)
                        }
                        if (ownsFlow() && release()) {
                            try {
                                dispatch?.invoke()
                            } finally {
                                onClosed()
                            }
                        }
                    }
                    scheduleCleanupDeadline?.invoke(deadline)
                    afterCleanup { settle.getAndSet(null)?.invoke(false) }
                }
            }
        }
    }
}
