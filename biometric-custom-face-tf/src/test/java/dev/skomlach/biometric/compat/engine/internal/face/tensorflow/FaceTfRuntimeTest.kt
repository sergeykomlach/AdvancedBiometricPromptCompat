package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class FaceTfRuntimeTest {
    @Test
    fun delegateLifecycleRemainsOnOneThreadAcrossCallers() {
        val events = ArrayList<Pair<String, Thread>>()
        val runtime = FaceTfInference.call {
            events += "open delegate" to Thread.currentThread()
            FaceTfRuntime(
                openGpu = {
                    FaceTfSession.openGpu(AutoCloseable {
                        events += "close delegate" to Thread.currentThread()
                    }) {
                        events += "open interpreter" to Thread.currentThread()
                        AutoCloseable { events += "close interpreter" to Thread.currentThread() }
                    }
                },
                openCpu = { error("GPU unexpectedly lost") }
            )
        }
        val inference = FutureTask<Unit> {
            FaceTfInference.call {
                runtime.run { events += "invoke" to Thread.currentThread() }
            }
        }
        Thread(inference, "FaceTfTestCaller").start()
        inference.get(5, TimeUnit.SECONDS)
        FaceTfInference.call { runtime.close() }

        assertEquals(
            listOf("open delegate", "open interpreter", "invoke", "close interpreter", "close delegate"),
            events.map { it.first }
        )
        events.forEach { assertSame(events.first().second, it.second) }
    }

    @Test
    fun failedGpuInitializationReleasesDelegateBeforeOpeningSameModelOnCpu() {
        val events = ArrayList<String>()
        FaceTfInference.call {
            FaceTfRuntime(
                openGpu = {
                    FaceTfSession.openGpu(AutoCloseable { events += "close GPU delegate" }) {
                        error("GPU model initialization failed")
                    }
                },
                openCpu = {
                    events += "open CPU model"
                    AutoCloseable { events += "close CPU model" }
                }
            ).use { runtime -> runtime.run { events += "evaluate model on CPU" } }
        }
        assertEquals(
            listOf("close GPU delegate", "open CPU model", "evaluate model on CPU", "close CPU model"),
            events
        )
    }

    @Test
    fun failedGpuInvocationRetriesCpuAndReturnsTheLivenessModelsDecision() {
        val events = ArrayList<String>()
        class LivenessModel(val backend: String) : AutoCloseable {
            override fun close() { events += "close $backend model" }
        }

        FaceTfInference.call {
            FaceTfRuntime(
                openGpu = {
                    FaceTfSession.openGpu(AutoCloseable { events += "close GPU delegate" }) {
                        LivenessModel("GPU")
                    }
                },
                openCpu = {
                    events += "open CPU model"
                    LivenessModel("CPU")
                }
            ).use { runtime ->
                assertEquals(0.8f, runtime.run { model ->
                    events += "invoke ${model.backend}"
                    check(model.backend == "CPU") { "GPU invocation failed" }
                    0.8f
                }, 0f)
                assertEquals("CPU", runtime.run { it.backend })
            }
        }
        assertEquals(
            listOf("invoke GPU", "close GPU model", "close GPU delegate", "open CPU model", "invoke CPU", "close CPU model"),
            events
        )
    }
}
