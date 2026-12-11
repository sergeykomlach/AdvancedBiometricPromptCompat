package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/** The GPU delegate must be created, invoked and closed on the same OS thread. */
internal object FaceTfInference {
    @Volatile private var owner: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "FaceTfInference").apply {
            isDaemon = true
            owner = this
        }
    }

    fun execute(action: () -> Unit) = executor.execute(action)

    fun <T> call(action: () -> T): T {
        if (Thread.currentThread() === owner) return action()
        val task = FutureTask { action() }
        executor.execute(task)
        var interrupted = false
        try {
            // The caller's model buffers must stay owned until native invocation returns.
            while (true) {
                try {
                    return task.get()
                } catch (_: InterruptedException) {
                    interrupted = true
                } catch (error: ExecutionException) {
                    throw error.cause ?: error
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}

/** Accessed only on [FaceTfInference]. A failed GPU attempt retries the same model on CPU. */
internal class FaceTfRuntime<Model : AutoCloseable>(
    openGpu: (() -> FaceTfSession<Model>?)? = null,
    private val openCpu: () -> Model,
    private val onGpuFailure: (Throwable) -> Unit = {}
) : AutoCloseable {
    private var session: FaceTfSession<Model>? =
        openGpu?.let { recoverGpuFailure(it) } ?: FaceTfSession(openCpu())

    fun <Result> run(invoke: (Model) -> Result): Result {
        val current = checkNotNull(session) { "FaceTF model is closed" }
        if (current.delegate == null) return invoke(current.model)
        return try {
            invoke(current.model)
        } catch (error: RuntimeException) {
            retryOnCpu(error, invoke)
        } catch (error: LinkageError) {
            retryOnCpu(error, invoke)
        }
    }

    private fun <Result> retryOnCpu(error: Throwable, invoke: (Model) -> Result): Result {
        onGpuFailure(error)
        recoverGpuFailure { close() }
        val cpu = openCpu()
        session = FaceTfSession(cpu)
        return invoke(cpu)
    }

    private fun <Result> recoverGpuFailure(action: () -> Result): Result? {
        return try {
            action()
        } catch (error: RuntimeException) {
            onGpuFailure(error)
            null
        } catch (error: LinkageError) {
            onGpuFailure(error)
            null
        }
    }

    override fun close() {
        val current = session ?: return
        session = null
        current.delegate.use { current.model.close() }
    }
}

internal class FaceTfSession<Model : AutoCloseable>(
    val model: Model,
    val delegate: AutoCloseable? = null
) {
    companion object {
        fun <Delegate : AutoCloseable, Model : AutoCloseable> openGpu(
            delegate: Delegate,
            open: (Delegate) -> Model
        ): FaceTfSession<Model> {
            try {
                return FaceTfSession(open(delegate), delegate)
            } catch (error: Throwable) {
                runCatching { delegate.close() }.exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
        }
    }
}
