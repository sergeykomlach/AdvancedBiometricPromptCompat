package dev.skomlach.biometric.compat.engine.internal.voice

import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceCaptureOrchestratorTest {
    @Test fun absoluteDeadlineCutsShortTheNextRecordingWindow() {
        val tasks = ArrayDeque<Runnable>()
        val outcomes = mutableListOf<VoiceCaptureOutcome>()
        val main = Looper.getMainLooper()
        val capture = VoiceCaptureOrchestrator(16_000, Handler(main), { true }, { outcomes.add(it) },
            worker = { tasks.addLast(it) })
        capture.start(android.os.SystemClock.elapsedRealtime() + 125L)
        shadowOf(main).idleFor(125, TimeUnit.MILLISECONDS)
        assertEquals(listOf(VoiceCaptureOutcome.Timeout), outcomes)
        tasks.removeFirst().run()
        shadowOf(main).idleFor(10, TimeUnit.SECONDS)
        assertEquals(listOf(VoiceCaptureOutcome.Timeout), outcomes)
    }

    @Test fun stalledWorkerTimesOutAndCannotDeliverIntoTheNextCapture() {
        val tasks = ArrayDeque<Runnable>()
        val outcomes = mutableListOf<VoiceCaptureOutcome>()
        val main = Looper.getMainLooper()
        val capture = VoiceCaptureOrchestrator(16_000, Handler(main), { true }, { outcomes.add(it) },
            maxCaptureWindowMs = 50, worker = { tasks.addLast(it) })

        capture.start()
        shadowOf(main).idleFor(1_050, TimeUnit.MILLISECONDS)
        assertEquals(listOf(VoiceCaptureOutcome.Timeout), outcomes)

        capture.start()
        tasks.removeFirst().run()
        shadowOf(main).idle()
        assertEquals(listOf(VoiceCaptureOutcome.Timeout), outcomes)
        capture.cancel()
        tasks.removeFirst().run()
        shadowOf(main).idleFor(1_050, TimeUnit.MILLISECONDS)
        assertEquals(listOf(VoiceCaptureOutcome.Timeout), outcomes)
    }
}
