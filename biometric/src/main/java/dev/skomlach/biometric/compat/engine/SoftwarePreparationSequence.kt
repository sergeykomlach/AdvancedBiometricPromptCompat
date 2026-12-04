package dev.skomlach.biometric.compat.engine

import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.PreparationCallback
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE
import dev.skomlach.biometric.compat.custom.AbstractSoftwareBiometricManager.Companion.CUSTOM_BIOMETRIC_ERROR_TIMEOUT
import dev.skomlach.biometric.compat.isSkippablePreparationError
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl

/** Owns provider selection, preparation and any user interaction until one result is delivered. */
internal class OwnedSoftwarePreparation(
    callback: PreparationCallback,
    private val ownsFlow: () -> Boolean,
    private val preparationTimeoutMillis: Long,
    private val allowUserInteraction: Boolean,
    private val postDeadline: (Runnable, Long) -> Unit,
    private val removeDeadline: (Runnable) -> Unit
) : PreparationCallback() {
    private var callback: PreparationCallback? = callback
    private var deadline: Runnable? = null
    private var cancelUserAction: Runnable? = null

    @Synchronized
    fun start() {
        if (isActive()) scheduleDeadline(preparationTimeoutMillis)
    }

    @Synchronized
    fun isActive(): Boolean = callback != null && ownsFlow()

    @Synchronized
    override fun onAwaitingUserAction(timeoutMillis: Long, cancel: Runnable): Boolean {
        if (!allowUserInteraction || timeoutMillis !in 1L..60_000L || !isActive() ||
            cancelUserAction != null
        ) return false

        cancelUserAction = cancel
        scheduleDeadline(timeoutMillis + preparationTimeoutMillis)
        return true
    }

    fun onProviderFinished() {
        val cancel = synchronized(this) {
            val pending = cancelUserAction ?: return
            cancelUserAction = null
            if (isActive()) scheduleDeadline(preparationTimeoutMillis)
            pending
        }
        releaseUserAction(cancel)
    }

    fun cancel() = finish()

    override fun onPrepared() = finish { onPrepared() }

    override fun onPreparationError(errMsgId: Int, errString: CharSequence?) =
        finish { onPreparationError(errMsgId, errString) }

    override fun onPreparationCanceled() = finish { onPreparationCanceled() }

    private fun scheduleDeadline(delay: Long) {
        deadline?.let(removeDeadline)
        val task = object : Runnable {
            override fun run() = finish(expectedDeadline = this) {
                onPreparationError(CUSTOM_BIOMETRIC_ERROR_TIMEOUT, null)
            }
        }
        deadline = task
        postDeadline(task, delay)
    }

    private fun finish(
        expectedDeadline: Runnable? = null,
        deliver: (PreparationCallback.() -> Unit)? = null
    ) {
        val (receiver, cancel) = synchronized(this) {
            if (expectedDeadline != null && deadline !== expectedDeadline) return
            val receiver = callback ?: return
            callback = null
            deadline?.let(removeDeadline)
            deadline = null
            val cancel = cancelUserAction
            cancelUserAction = null
            receiver to cancel
        }
        if (cancel != null) releaseUserAction(cancel)
        if (ownsFlow()) deliver?.invoke(receiver)
    }

    private fun releaseUserAction(cancel: Runnable) {
        runCatching(cancel::run).onFailure { BiometricLoggerImpl.e(it) }
    }
}

/**
 * Sequential preparation keeps fallback in the failed provider's position.
 * Every asynchronous attempt may advance once, and only while its owning flow is active.
 */
internal fun <T> prepareSoftwareSequence(
    modules: List<T>,
    prepare: (T, PreparationCallback) -> Unit,
    onModuleSkipped: (T) -> Unit,
    callback: PreparationCallback,
    isActive: () -> Boolean,
    dispatchFallback: (Runnable) -> Unit = Runnable::run,
    dispatchContinuation: (Runnable) -> Unit = Runnable::run,
    dispatchPrepare: (Runnable) -> Unit = Runnable::run,
    dispatchPreflight: (Runnable) -> Unit = Runnable::run,
    shouldPrepare: (T) -> Boolean = { true },
    onProviderException: (Throwable) -> Unit = {},
    onProviderFinished: () -> Unit = {},
    onUserActionDeferred: ((T) -> Unit)? = null,
    fallbackFor: (T) -> T?
) {
    fun prepareNext(remaining: List<T>, index: Int) {
        if (!isActive()) return
        if (index >= remaining.size) {
            callback.onPrepared()
            return
        }
        val module = remaining[index]
        val attempt = object : PreparationCallback() {
            private var completed = false
            private var userActionDeferred = false

            @Synchronized
            override fun onAwaitingUserAction(timeoutMillis: Long, cancel: Runnable): Boolean {
                if (completed || !isActive() || timeoutMillis !in 1L..60_000L) return false
                if (onUserActionDeferred == null) return callback.onAwaitingUserAction(timeoutMillis, cancel)
                userActionDeferred = true
                return false
            }

            private fun complete(action: () -> Unit) {
                synchronized(this) {
                    if (completed || !isActive()) return
                    completed = true
                }
                onProviderFinished()
                dispatchContinuation(Runnable { if (isActive()) action() })
            }

            override fun onPrepared() = complete {
                prepareNext(remaining, index + 1)
            }

            private fun continueAfterDeferringUserAction(): Boolean {
                if (!userActionDeferred || onUserActionDeferred == null) return false
                onUserActionDeferred(module)
                prepareNext(remaining, index + 1)
                return true
            }

            override fun onPreparationError(errMsgId: Int, errString: CharSequence?) = complete {
                if (continueAfterDeferringUserAction()) return@complete
                if (isSkippablePreparationError(errMsgId)) {
                    onModuleSkipped(module)
                    if (!isActive()) return@complete
                    dispatchFallback(Runnable {
                        if (!isActive()) return@Runnable
                        val fallback = runCatching { fallbackFor(module) }
                        dispatchContinuation(Runnable {
                            if (!isActive()) return@Runnable
                            fallback.onSuccess {
                                if (it != null) {
                                    prepareNext(remaining.toMutableList().also { next -> next[index] = it }, index)
                                } else prepareNext(remaining, index + 1)
                            }.onFailure { callback.onPreparationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, it.message) }
                        })
                    })
                    return@complete
                }
                callback.onPreparationError(errMsgId, errString)
            }

            override fun onPreparationCanceled() = complete {
                if (!continueAfterDeferringUserAction()) callback.onPreparationCanceled()
            }
        }
        fun runProviderStep(action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                onProviderException(error)
                attempt.onPreparationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, null)
            } catch (error: LinkageError) {
                onProviderException(error)
                attempt.onPreparationError(CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE, null)
            }
        }
        dispatchPreflight(Runnable {
            if (!isActive()) return@Runnable
            runProviderStep {
                if (shouldPrepare(module)) {
                    dispatchPrepare(Runnable {
                        if (isActive()) runProviderStep { prepare(module, attempt) }
                    })
                } else {
                    attempt.onPrepared()
                }
            }
        })
    }
    prepareNext(modules, 0)
}
