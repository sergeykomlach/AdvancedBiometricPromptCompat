package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class FaceTfRuntimeTest {
    private val gpu = FaceTfInferenceThread("FaceTfRuntimeTestGpu")

    @Test
    fun slowGpuStartupLeavesCpuReadyAndRetirementDisposesTheLateModel() {
        val compiling = CountDownLatch(1)
        val finishCompilation = CountDownLatch(1)
        val released = CountDownLatch(1)
        val runtime = FaceTfInference.call {
            FaceTfRuntime(
                openCpu = { AutoCloseable {} },
                gpuWorker = gpu,
                openGpu = {
                    compiling.countDown()
                    check(finishCompilation.await(5, TimeUnit.SECONDS))
                    AutoCloseable { released.countDown() }
                }
            )
        }
        try {
            assertTrue(compiling.await(5, TimeUnit.SECONDS))
            val cpuResult = FutureTask {
                FaceTfInference.call {
                    runtime.evaluate { "ready" }.also { runtime.close() }
                }
            }
            Thread(cpuResult, "FaceTfRuntimeTestCaller").start()
            assertEquals(FaceTfResult("ready", TfBackend.CPU), cpuResult.get(2, TimeUnit.SECONDS))
        } finally {
            finishCompilation.countDown()
            FaceTfInference.call { runtime.close() }
        }
        assertTrue(released.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun gpuModelStaysOnItsOwnerAndInvocationFailureUsesExistingCpu() {
        val operations = CopyOnWriteArrayList<String>()
        val gpuThreads = CopyOnWriteArrayList<Thread>()
        class Model(val backend: TfBackend) : AutoCloseable {
            override fun close() {
                operations += "close $backend"
                if (backend == TfBackend.GPU) gpuThreads += Thread.currentThread()
            }
        }
        val runtime = FaceTfInference.call {
            FaceTfRuntime(
                openCpu = { operations += "open CPU"; Model(TfBackend.CPU) },
                gpuWorker = gpu,
                openGpu = {
                    operations += "open GPU"
                    gpuThreads += Thread.currentThread()
                    Model(TfBackend.GPU)
                }
            )
        }
        try {
            gpu.call { }
            FaceTfInference.call {
                assertEquals(TfBackend.GPU, runtime.backend)
                val score = runtime.evaluate {
                    operations += "invoke ${it.backend}"
                    if (it.backend == TfBackend.GPU) {
                        gpuThreads += Thread.currentThread()
                        error("GPU invocation failed")
                    }
                    0.8f
                }
                assertEquals(FaceTfResult(0.8f, TfBackend.CPU), score)
                assertEquals(TfBackend.CPU, runtime.backend)
            }
        } finally {
            FaceTfInference.call { runtime.close() }
            gpu.call { }
        }
        assertEquals(1, operations.count { it == "open CPU" })
        assertEquals(1, operations.count { it == "close GPU" })
        assertEquals(3, gpuThreads.size)
        gpuThreads.forEach { assertSame(gpuThreads.first(), it) }
    }

    @Test
    fun failedGpuInitializationLeavesCpuAsTheOnlyBackend() {
        val failures = CopyOnWriteArrayList<Throwable>()
        val runtime = FaceTfInference.call {
            FaceTfRuntime(
                openCpu = { AutoCloseable {} },
                gpuWorker = gpu,
                openGpu = { error("GPU initialization failed") },
                onGpuFailure = failures::add
            )
        }
        try {
            gpu.call { }
            assertEquals(1, failures.size)
            assertEquals(TfBackend.CPU, FaceTfInference.call { runtime.evaluate { 0.2f } }.backend)
        } finally {
            FaceTfInference.call { runtime.close() }
        }
    }

    @Test
    fun busyGpuWorkerRunsTheCurrentFrameOnCpuWithoutDisablingGpu() {
        val compiling = CountDownLatch(1)
        val finishCompilation = CountDownLatch(1)
        val runtime = FaceTfInference.call {
            FaceTfRuntime(
                openCpu = { AutoCloseable {} },
                gpuWorker = gpu,
                openGpu = { AutoCloseable {} }
            )
        }
        try {
            gpu.call { }
            gpu.execute {
                compiling.countDown()
                check(finishCompilation.await(5, TimeUnit.SECONDS))
            }
            assertTrue(compiling.await(5, TimeUnit.SECONDS))
            val frame = FutureTask { FaceTfInference.call { runtime.evaluate { 0.2f } } }
            Thread(frame, "FaceTfRuntimeTestCaller").start()
            assertEquals(TfBackend.CPU, frame.get(2, TimeUnit.SECONDS).backend)
            assertEquals(TfBackend.GPU, runtime.backend)
            finishCompilation.countDown()
            gpu.call { }
            assertEquals(TfBackend.GPU, FaceTfInference.call { runtime.evaluate { 0.2f } }.backend)
        } finally {
            finishCompilation.countDown()
            FaceTfInference.call { runtime.close() }
            gpu.call { }
        }
    }
}
