package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class FaceTfAutoSessionTest {
    private fun sample(backend: TfBackend, ms: Long) = FaceTfFrameTiming(backend).apply {
        recognition(backend, ms * 750_000)
        liveness(backend, ms * 250_000)
    }

    private fun history(cpu: Long, gpu: Long, gpuTail: Long = gpu, outliers: Int = 0): LongArray =
        longArrayOf(20, 1, 0, 0, 0, 0) + LongArray(20) { cpu * 1_000_000 } +
            LongArray(20) { (if (it < outliers) gpuTail else gpu) * 1_000_000 }

    private fun FaceTfAutoSession.capture(vararg durations: Long): LongArray {
        for (ms in durations) observe(sample(backend, ms))
        return checkNotNull(snapshot())
    }

    @Test fun onlyTrustedPairedAutoAuthenticationParticipates() {
        fun enabled(base: TensorFlowFaceConfig, enroll: Boolean = false, trusted: Boolean = true): Boolean =
            TfLiteBackendHelper.resolveEffectiveConfig(base, 35, 8) { true }.canTuneFaceTf(enroll, trusted)
        val base = TensorFlowFaceConfig()
        assertTrue(enabled(base))
        for (mode in TensorFlowBackendPreference.entries.filterNot { it == TensorFlowBackendPreference.AUTO }) {
            assertFalse(enabled(base.copy(backendPreference = mode)))
        }
        assertFalse(enabled(base, enroll = true))
        assertFalse(enabled(base, trusted = false))
        assertFalse(enabled(base.copy(allowAdaptiveDeviceTuning = false)))
        assertFalse(enabled(base.copy(antiSpoofingOnAuthentication = false)))
        assertFalse(enabled(base.copy(antiSpoofingEnabled = false)))
        assertFalse(enabled(base.copy(antiSpoofingMode = AntiSpoofingMode.OFF)))
    }

    @Test fun runtimeResolutionPreservesExplicitClassesAndDoesNotDependOnEgl() {
        val base = TensorFlowFaceConfig()
        val automatic = TfLiteBackendHelper.resolveRuntimeConfig(base)
        val high = TfLiteBackendHelper.resolveRuntimeConfig(base.copy(forceDeviceClass = DevicePerformanceClass.HIGH_END))
        assertEquals(DevicePerformanceClass.HIGH_END, high.deviceClass)
        assertEquals(high.copy(base = base, deviceClass = automatic.deviceClass), automatic)
    }

    @Test fun gpuMustImproveMedianWithoutRegressingTailOrMissingMoreDeadlines() {
        fun choose(values: LongArray) = FaceTfAutoSession(values, gpuReady = true).backend
        assertEquals(TfBackend.GPU, choose(history(61, 55)))
        assertEquals(TfBackend.CPU, choose(history(82, 94)))
        assertEquals(TfBackend.CPU, choose(history(76, 81)))
        assertEquals(TfBackend.CPU, choose(history(62, 53, 98, 2)))
        assertEquals(TfBackend.CPU, choose(history(100, 95)))
        assertEquals(TfBackend.CPU, choose(history(90, 65, 101, 1)))
        assertEquals(TfBackend.GPU, choose(history(90, 65, 100, 1)))
    }

    @Test fun trialsAreBoundedPinnedAndGroupedBeforeCommittingToTheWinner() {
        var saved = longArrayOf()
        for (expected in listOf(TfBackend.CPU, TfBackend.CPU, TfBackend.GPU, TfBackend.GPU)) {
            val session = FaceTfAutoSession(saved, true)
            assertEquals(expected, session.backend)
            repeat(100) { session.observe(sample(expected, if (expected == TfBackend.CPU) 80 else 50)) }
            assertEquals(expected, session.backend)
            saved = session.snapshot()!!
        }
        assertEquals(6 + 24 + 24, saved.size)
        assertEquals(TfBackend.GPU, FaceTfAutoSession(saved, true).backend)
        assertEquals(TfBackend.CPU, FaceTfAutoSession(saved, false).backend)
        // A sustained regression should evict old timings and move the next capture back to CPU.
        val slower = FaceTfAutoSession(saved, true)
        repeat(12) { slower.observe(sample(TfBackend.GPU, 113)) }
        assertEquals(TfBackend.CPU, FaceTfAutoSession(slower.snapshot(), true).backend)
    }

    @Test fun revisitStaleAlternativeWithoutUnboundedGrowth() {
        var saved = history(52, 70)
        val choices = List(50) {
            val session = FaceTfAutoSession(saved, true)
            repeat(10) { session.observe(sample(session.backend, if (session.backend == TfBackend.CPU) 52 else 70)) }
            saved = session.snapshot()!!
            assertTrue(saved.size <= 78)
            session.backend
        }
        assertEquals(3, choices.count { it == TfBackend.GPU })
    }

    @Test fun shortCapturesPayOneRoundTripAndSlowFirstPairDefersExtraProbes() {
        var saved = longArrayOf()
        val choices = List(64) { i ->
            val session = FaceTfAutoSession(saved, true)
            saved = when (session.backend) {
                TfBackend.CPU -> session.capture(if (i == 14) 180 else 80, 80, 80, 80)
                TfBackend.GPU -> session.capture(92, 92, 92, 92)
            }
            session.backend
        }
        assertEquals(List(7) { TfBackend.CPU } + List(7) { TfBackend.GPU }, choices.take(14))
        assertTrue(choices.subList(14, 62).all { it == TfBackend.CPU })
        assertEquals(TfBackend.GPU, choices[62])
        assertEquals(TfBackend.CPU, choices[63])
    }

    @Test fun fastGpuRecoversFromTwoOldSpikesOnlyAfterFreshTrial() {
        var saved = history(62, 50, 90, 2)
        // Keep the slow samples at the newest end, so one probe cannot evict them by FIFO.
        saved.reverse(26, saved.size)
        repeat(7) {
            val cpu = FaceTfAutoSession(saved, true)
            assertEquals(TfBackend.CPU, cpu.backend)
            saved = cpu.capture(62, 62, 62, 62)
        }
        val pending = FaceTfAutoSession(saved, false)
        assertEquals(TfBackend.CPU, pending.backend)
        saved = pending.capture(65, 65, 65, 65)
        val probe = FaceTfAutoSession(saved, true)
        assertEquals(TfBackend.GPU, probe.backend)
        assertNull(probe.snapshot())
        saved = probe.capture(55, 50, 50, 50)
        assertEquals(3L, saved[5])
        repeat(6) {
            val fresh = FaceTfAutoSession(saved, true)
            assertEquals(TfBackend.GPU, fresh.backend)
            saved = fresh.capture(55, 50, 50, 50)
        }
        assertEquals(TfBackend.GPU, FaceTfAutoSession(saved, true).backend)
        assertEquals(21, saved.size - 6 - saved[0].toInt())
    }

    @Test fun trialSurvivesPendingGpuButStopsWhenSlowFramesReturn() {
        val due = history(62, 50, 90, 2).apply { this[1] = 8 }
        val promising = FaceTfAutoSession(due, true).capture(55, 50, 50, 50)
        val interrupted = FaceTfAutoSession(promising, false)
        assertEquals(TfBackend.CPU, interrupted.backend)
        val retry = FaceTfAutoSession(interrupted.capture(60, 62, 62, 62), true)
        assertEquals(TfBackend.GPU, retry.backend)
        val slow = retry.capture(60, 150, 150, 150)
        assertEquals(TfBackend.CPU, FaceTfAutoSession(slow, true).backend)
    }

    @Test fun badProbeOrIncompleteTrialCannotDisplaceReliableCpu() {
        val due = history(62, 50, 90, 2).apply { this[1] = 8 }
        val probe = FaceTfAutoSession(due, true)
        assertEquals(TfBackend.GPU, probe.backend)
        val next = probe.capture(52, 50, 90, 108)
        assertEquals(TfBackend.CPU, FaceTfAutoSession(next, true).backend)
        val brief = FaceTfAutoSession(due, true).capture(55, 50)
        assertEquals(TfBackend.CPU, FaceTfAutoSession(brief, true).backend)
    }

    private fun fullHistoryDueForGpuProbe() = longArrayOf(36, 16, 0, 0, 0, 0) +
        LongArray(36) { 62_000_000L } + 120_000_000L + LongArray(35) { 50_000_000L }

    @Test fun rejectedOrShortGpuProbeCannotEvictTheOldestDeadlineMissFromAFullBuffer() {
        val due = fullHistoryDueForGpuProbe()
        // Evicting the only missed GPU deadline would let the faster GPU win prematurely.
        for (frames in listOf(longArrayOf(55, 50, 50, 80), longArrayOf(55, 50))) {
            val probe = FaceTfAutoSession(due, true)
            assertEquals(TfBackend.GPU, probe.backend)
            val saved = probe.capture(*frames)
            assertEquals(TfBackend.CPU, FaceTfAutoSession(saved, true).backend)
            assertArrayEquals(longArrayOf(36, 1, 1, 0, 55_000_000, 0) + due.drop(6), saved)
        }
    }

    @Test fun abandonedGpuTrialRestoresBothFullBuffersEvenOnTheTwentiethPair() {
        val due = fullHistoryDueForGpuProbe()
        val first = FaceTfAutoSession(due, true).capture(55, 50, 50, 50)
        val aborted = FaceTfAutoSession(first, true).capture(55, 80, 80, 80)
        assertEquals(TfBackend.CPU, FaceTfAutoSession(aborted, true).backend)
        assertArrayEquals(due.drop(6).toLongArray(), aborted.drop(6).toLongArray())

        var saved = first
        repeat(4) { saved = FaceTfAutoSession(saved, true).capture(55, 50, 50, 50, 50) }
        assertEquals(19L, saved[5])
        assertEquals(6 + 36 + 36 + 19, saved.size)
        val last = FaceTfAutoSession(saved, true)
        assertEquals(TfBackend.GPU, last.backend)
        val rejected = last.capture(55, 125)
        assertEquals(TfBackend.CPU, FaceTfAutoSession(rejected, true).backend)
        assertArrayEquals(due.drop(6).toLongArray(), rejected.drop(6).toLongArray())

        val accepted = FaceTfAutoSession(saved, true).capture(55, 50)
        assertEquals(TfBackend.GPU, FaceTfAutoSession(accepted, true).backend)
        assertEquals(0L, accepted[5])
        assertArrayEquals(LongArray(20) { 50_000_000L }, accepted.drop(6 + 36).toLongArray())
    }

    @Test fun rejectedCpuProbeCannotDisplaceReliableGpuWithFullBuffers() {
        val due = longArrayOf(36, 16, 1, 0, 0, 0) + LongArray(18) { 64_000_000L } +
            LongArray(18) { 50_000_000L } + LongArray(36) { 50_000_000L }
        val probe = FaceTfAutoSession(due, true)
        assertEquals(TfBackend.CPU, probe.backend)
        val saved = probe.capture(55, 50, 55, 55)
        assertEquals(TfBackend.GPU, FaceTfAutoSession(saved, true).backend)
        assertArrayEquals(longArrayOf(36, 1, 0, 55_000_000, 0, 0) + due.drop(6), saved)
    }

    @Test fun recoveredCpuGetsFreshTrialEvenWhenItOnlyReachesParity() {
        var saved = history(100, 60).apply {
            this[1] = 16
            this[2] = 1
        }
        repeat(7) {
            val trial = FaceTfAutoSession(saved, true)
            assertEquals(TfBackend.CPU, trial.backend)
            saved = trial.capture(62, 61, 61, 61)
        }
        assertEquals(TfBackend.CPU, FaceTfAutoSession(saved, true).backend)
    }

    @Test fun incompletePairsCpuRetriesAndInvalidTimingsCannotTrainGpu() {
        val session = FaceTfAutoSession(history(76, 50), true)
        val gpu = TfBackend.GPU
        val cpu = TfBackend.CPU
        session.observe(sample(cpu, 60))
        session.observe(FaceTfFrameTiming(gpu).apply { recognition(gpu, 10) })
        session.observe(FaceTfFrameTiming(gpu).apply { liveness(gpu, 10) })
        session.observe(sample(gpu, 60).apply { liveness(cpu, 10) })
        session.observe(sample(gpu, 60).apply { recognition(cpu, 10) })
        session.observe(sample(gpu, 0))
        session.observe(sample(gpu, 31_000))
        assertNull(session.snapshot())
    }

    @Test fun skipOnlyFirstCompletePairSoStartupCannotSkewSteadyState() {
        val cpu = TfBackend.CPU
        val session = FaceTfAutoSession(longArrayOf(), true)
        session.observe(FaceTfFrameTiming(cpu).apply { recognition(cpu, 10) })
        session.observe(sample(cpu, 147))
        assertNull(session.snapshot())
        session.observe(sample(cpu, 62))
        assertTrue(session.snapshot()!!.contentEquals(longArrayOf(1, 1, 0, 0, 0, 0, 62_000_000)))
    }

    @Test fun malformedOrUnavailableHistoryCannotPromoteGpu() {
        for (bad in listOf(null, longArrayOf(4), longArrayOf(100, 0), longArrayOf(Long.MIN_VALUE, 1),
            history(70, 55).apply { this[1] = -1 }, history(70, 55).apply { this[2] = 2 },
            history(70, 55).apply { this[3] = Long.MAX_VALUE }, history(70, 55).apply { this[4] = -1 },
            history(70, 55).apply { this[5] = Long.MIN_VALUE },
            history(70, 55).apply { this[5] = 3 },
            fullHistoryDueForGpuProbe().apply { this[5] = 2 },
            fullHistoryDueForGpuProbe().apply { this[5] = 20 } + LongArray(20) { 1L },
            history(70, 55).apply { this[5] = Long.MAX_VALUE }, history(70, 55).apply { this[6] = 0 })) {
            assertEquals(TfBackend.CPU, FaceTfAutoSession(bad, true).backend)
        }
        val pending = FaceTfAutoSession(null, true)
        pending.observe(sample(TfBackend.CPU, 60))
        assertNull(pending.snapshot())
    }

    @Test fun pendingGpuAndDiskCannotHoldFirstDecisionOrCpuWork() {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val runtime = FaceTfRuntime(
            openCpu = { AutoCloseable {} },
            gpuWorker = FaceTfInferenceThread("AutoTestGpu"),
            openGpu = {
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                AutoCloseable {}
            }
        )
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val decision = FutureTask {
                val store = FaceTfAutoStore(java.util.concurrent.Executor { /* paused I/O queue */ }, { 0L }) {
                    error("no synchronous reads")
                }
                val ready = runtime.backend == TfBackend.GPU
                assertEquals(TfBackend.CPU, FaceTfAutoSession(store.load(), ready).backend)
                assertEquals(TfBackend.CPU, FaceTfAutoSession(history(75, 50), ready).backend)
                FaceTfInference.call { runtime.evaluate { 42 } }
            }
            Thread(decision).start()
            assertEquals(FaceTfResult(42, TfBackend.CPU), decision.get(1, TimeUnit.SECONDS))
        } finally {
            runtime.close()
            release.countDown()
        }
    }
}
