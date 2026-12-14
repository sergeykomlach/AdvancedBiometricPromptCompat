package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import java.nio.ByteBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/** Run only after the native call returns. The next capture can reuse the allocation. */
internal fun clearFaceInput(pixels: IntArray, input: ByteBuffer) {
    pixels.fill(0)
    input.clear()
    while (input.remaining() >= Long.SIZE_BYTES) input.putLong(0L)
    while (input.hasRemaining()) input.put(0)
    input.rewind()
}

/** GPU adapters own the scratch array and readback copy. The CPU may still need the input. */
internal inline fun <T> withFaceGpuBuffers(
    input: ByteBuffer,
    scratch: FloatArray,
    infer: (FloatArray) -> FloatArray,
    consume: (FloatArray) -> T
): T {
    try {
        input.rewind()
        input.asFloatBuffer().get(scratch)
        val output = infer(scratch)
        try {
            return consume(output)
        } finally {
            output.fill(0f)
        }
    } finally {
        scratch.fill(0f)
    }
}

/** A native model stays on the thread that created it. */
internal class FaceTfInferenceThread(name: String) {
    @Volatile private var owner: Thread? = null
    private val queueLock = Any()
    private var pending = 0
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, name).apply {
            isDaemon = true
            owner = this
        }
    }

    fun execute(action: () -> Unit) = synchronized(queueLock) {
        pending++
        executor.execute {
            try {
                action()
            } finally {
                finishTask()
            }
        }
    }

    fun <T> call(action: () -> T): T {
        if (Thread.currentThread() === owner) return action()
        return await(checkNotNull(submit(action, onlyIfIdle = false)))
    }

    fun <T : Any> tryCall(action: () -> T): T? {
        if (Thread.currentThread() === owner) return action()
        return submit(action, onlyIfIdle = true)?.let(::await)
    }

    private fun <T> submit(action: () -> T, onlyIfIdle: Boolean): FutureTask<T>? = synchronized(queueLock) {
        if (onlyIfIdle && pending != 0) return null
        val task = FutureTask {
            try {
                action()
            } finally {
                finishTask()
            }
        }
        pending++
        executor.execute(task)
        task
    }

    private fun finishTask() {
        synchronized(queueLock) { pending-- }
    }

    private fun <T> await(task: FutureTask<T>): T {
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

internal val FaceTfInference = FaceTfInferenceThread("FaceTfInference")
internal val FaceTfRecognitionGpu = FaceTfInferenceThread("FaceTfRecognitionGpu")
internal val FaceTfLivenessGpu = FaceTfInferenceThread("FaceTfLivenessGpu")

internal data class FaceTfResult<T>(val value: T, val backend: TfBackend)

/** CPU readiness and cancellation stay independent of GPU startup. */
internal class FaceTfRuntime<Model : AutoCloseable>(
    openCpu: () -> Model,
    private val gpuWorker: FaceTfInferenceThread? = null,
    openGpu: (() -> Model)? = null,
    private val onGpuFailure: (Throwable) -> Unit = {}
) : AutoCloseable {
    private var cpu: Model? = openCpu()
    private val gpuLock = Any()
    @Volatile private var gpu: Model? = null
    private var allowGpu = openGpu != null

    init {
        if (openGpu != null) {
            checkNotNull(gpuWorker).execute {
                if (!synchronized(gpuLock) { allowGpu }) return@execute
                val candidate = recoverGpuFailure(openGpu) ?: return@execute
                val installed = synchronized(gpuLock) {
                    if (allowGpu) {
                        gpu = candidate
                        true
                    } else false
                }
                if (!installed) recoverGpuFailure { candidate.close() }
            }
        }
    }

    val backend: TfBackend get() = if (gpu != null) TfBackend.GPU else TfBackend.CPU

    fun <T> evaluate(invoke: (Model) -> T): FaceTfResult<T> {
        val current = gpu
        if (current != null) {
            try {
                checkNotNull(gpuWorker).tryCall { FaceTfResult(invoke(current), TfBackend.GPU) }
                    ?.let { return it }
            } catch (error: RuntimeException) {
                disableGpu()
                onGpuFailure(error)
            } catch (error: LinkageError) {
                disableGpu()
                onGpuFailure(error)
            }
        }
        return FaceTfResult(runCpu(invoke), TfBackend.CPU)
    }

    fun <T> runCpu(invoke: (Model) -> T): T =
        invoke(checkNotNull(cpu) { "FaceTF model is closed" })

    fun disableGpu() {
        val previous = synchronized(gpuLock) {
            allowGpu = false
            gpu.also { gpu = null }
        }
        if (previous != null) checkNotNull(gpuWorker).execute {
            recoverGpuFailure { previous.close() }
        }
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
        disableGpu()
        val current = cpu ?: return
        cpu = null
        current.close()
    }
}
