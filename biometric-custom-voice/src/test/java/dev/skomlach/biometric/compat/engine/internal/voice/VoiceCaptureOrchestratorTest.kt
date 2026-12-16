package dev.skomlach.biometric.compat.engine.internal.voice

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAudioRecord
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceCaptureOrchestratorTest {
    @Test fun muteDuringReadStopsTheRecorderBeforeProcessingMoreAudio() {
        val app = requireNotNull(AndroidContext.appInstance)
        val granted = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val audio = requireNotNull(app.getSystemService(AudioManager::class.java))
        val wasMuted = audio.isMicrophoneMute
        val main = Looper.getMainLooper()
        val outcomes = mutableListOf<VoiceCaptureOutcome>()
        var reads = 0
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, count: Int, blocking: Boolean): Int {
                audio.isMicrophoneMute = true
                return if (++reads == 1) count else -1
            }
        })
        try {
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            audio.isMicrophoneMute = false
            val capture = VoiceCaptureOrchestrator(16_000, Handler(main), { true }, outcomes::add,
                worker = { it.run() })
            capture.start()
            shadowOf(main).idle()
            assertEquals(1, reads)
            val rejected = outcomes.single() as VoiceCaptureOutcome.Rejected
            assertEquals(VoiceCaptureRejectReason.RECORDER_FAILURE, rejected.decision.rejectReason)
        } finally {
            ShadowAudioRecord.clearSource()
            audio.isMicrophoneMute = wasMuted
            if (!granted) shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Test fun missingMicrophonePermissionRejectsBeforeReadingAnyFrame() {
        val app = requireNotNull(AndroidContext.appInstance)
        val granted = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val main = Looper.getMainLooper()
        var reads = 0
        val outcomes = mutableListOf<VoiceCaptureOutcome>()
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, count: Int, blocking: Boolean): Int {
                reads++
                return -1
            }
        })
        try {
            shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
            VoiceCaptureOrchestrator(16_000, Handler(main), { true }, outcomes::add,
                worker = { it.run() }).start()
            shadowOf(main).idle()
            assertEquals(0, reads)
            assertEquals(VoiceCaptureRejectReason.RECORDER_FAILURE,
                (outcomes.single() as VoiceCaptureOutcome.Rejected).decision.rejectReason)
        } finally {
            ShadowAudioRecord.clearSource()
            if (granted) shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        }
    }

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
