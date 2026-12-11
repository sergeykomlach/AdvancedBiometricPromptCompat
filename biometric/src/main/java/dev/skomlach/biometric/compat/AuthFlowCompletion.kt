package dev.skomlach.biometric.compat

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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
