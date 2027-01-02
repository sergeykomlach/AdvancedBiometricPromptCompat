package dev.skomlach.common.translate

import android.os.Looper
import dev.skomlach.common.network.TrustedTimeProvider
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A refresh or translation must release its caller even if the network stack is still unwinding. */
internal class WebFetchDeadline private constructor() {
    private val deadline = TrustedTimeProvider.deadline(TIMEOUT_MILLIS)
    private val connection = AtomicReference<HttpURLConnection?>()
    private val cancelled = AtomicBoolean(false)

    fun remainingMillis(): Int {
        val remaining = deadline.remainingMillis()
        if (remaining <= 0 || cancelled.get()) throw SocketTimeoutException("Web request deadline exceeded")
        return remaining.toInt()
    }

    fun attach(current: HttpURLConnection) {
        connection.set(current)
        remainingMillis()
    }

    fun disconnect(current: HttpURLConnection) {
        if (connection.compareAndSet(current, null)) current.disconnect()
    }

    private fun cancel() {
        cancelled.set(true)
        val current = connection.get() ?: return
        try {
            disconnects.execute { runCatching { disconnect(current) } }
        } catch (_: RejectedExecutionException) {
            // A worker may still be finishing a previous disconnect. Its socket read also has a timeout.
        }
    }

    companion object {
        private const val TIMEOUT_MILLIS = 15_000L
        private val requests = newPool("BiometricCompat-web")
        // All four request workers may be waiting for this same cold-start lookup.
        private val metadata = newPool("BiometricCompat-web-metadata", 2)
        private val disconnects = newPool("BiometricCompat-web-disconnect")

        private fun newPool(name: String, limit: Int = 4) = ThreadPoolExecutor(
            0, limit, 5L, TimeUnit.SECONDS, SynchronousQueue(),
            { task -> Thread(task, name).apply { isDaemon = true } }
        )

        fun <T> run(fetch: (WebFetchDeadline) -> T): T? = run(requests, fetch)

        fun <T> runMetadata(fetch: (WebFetchDeadline) -> T): T? = run(metadata, fetch)

        private fun <T> run(pool: ThreadPoolExecutor, fetch: (WebFetchDeadline) -> T): T? {
            if (Looper.myLooper() == Looper.getMainLooper()) return null
            val deadline = WebFetchDeadline()
            val task = FutureTask { fetch(deadline) }
            return try {
                pool.execute(task)
                task.get(deadline.remainingMillis().toLong(), TimeUnit.MILLISECONDS).also {
                    deadline.remainingMillis()
                }
            } catch (_: TimeoutException) {
                null
            } catch (_: SocketTimeoutException) {
                null
            } catch (_: RejectedExecutionException) {
                null
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (error: ExecutionException) {
                throw error.cause ?: error
            } finally {
                if (!task.isDone) {
                    task.cancel(true)
                    deadline.cancel()
                }
            }
        }
    }
}
