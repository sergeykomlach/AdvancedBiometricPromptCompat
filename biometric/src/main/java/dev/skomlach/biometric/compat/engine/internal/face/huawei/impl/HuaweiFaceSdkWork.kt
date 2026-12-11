package dev.skomlach.biometric.compat.engine.internal.face.huawei.impl

/** Retires callbacks immediately and serializes blocking SDK operations without holding the owner lock. */
internal class HuaweiFaceSdkWork(
    private val enqueue: (Runnable) -> Unit,
    private val removeQueued: (Runnable) -> Boolean,
    private val scheduleTimeout: (Runnable) -> Unit,
    private val removeTimeout: (Runnable) -> Unit
) {
    class Operation(
        val start: () -> Unit,
        val retire: () -> Boolean,
        val stop: (cancelCapture: Boolean) -> Unit,
        val onStartTimeout: () -> Unit
    )

    private inner class Attempt(val owner: Any, val operation: Operation) {
        var starting = true
        var enteredSdk = false

        val timeout = Runnable {
            val timedOut = synchronized(this@HuaweiFaceSdkWork) {
                if (current !== this || !starting) false
                else {
                    retire(this)
                    true
                }
            }
            if (timedOut) operation.onStartTimeout()
        }

        val task = Runnable {
            synchronized(this@HuaweiFaceSdkWork) {
                if (current !== this) return@Runnable
                enteredSdk = true
            }
            try {
                operation.start()
            } finally {
                synchronized(this@HuaweiFaceSdkWork) {
                    starting = false
                    removeTimeout(timeout)
                }
            }
        }
    }

    private var current: Attempt? = null

    @Synchronized
    fun start(owner: Any, isCanceled: () -> Boolean, create: () -> Operation) {
        if (isCanceled()) return
        current?.let(::retire)
        val attempt = Attempt(owner, create())
        current = attempt
        scheduleTimeout(attempt.timeout)
        enqueue(attempt.task)
    }

    @Synchronized
    fun cancel(owner: Any? = null) {
        val attempt = current ?: return
        if (owner == null || attempt.owner === owner) retire(attempt)
    }

    private fun retire(attempt: Attempt) {
        current = null
        val cancelCapture = attempt.operation.retire()
        removeTimeout(attempt.timeout)
        if (!removeQueued(attempt.task) && attempt.enteredSdk) {
            val stop = attempt.operation.stop
            enqueue(Runnable { stop(cancelCapture) })
        }
    }
}
