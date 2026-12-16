package dev.skomlach.biometric.compat.custom

import android.Manifest.permission.RECORD_AUDIO
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.skomlach.biometric.compat.utils.SensorCaptureCheck
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceRecorderTest {
    @Test fun firstFrameChecksImmediatelyAndDenialEndsOnlyThisStream() {
        var reads = 0
        var blocked = false
        val check = SensorCaptureCheck { reads++; blocked }
        assertFalse(check.blocksFrame(1_000))
        blocked = true
        assertFalse(check.blocksFrame(1_499))
        assertEquals(1, reads)
        assertTrue(check.blocksFrame(1_500))
        blocked = false
        assertTrue(check.blocksFrame(2_000))
        assertEquals(2, reads)
        assertFalse(SensorCaptureCheck { blocked }.blocksFrame(2_000))
    }

    @Test fun muteAfterLastFrameRejectsSampleAndNextCaptureRecovers() = withRecording { audio ->
        val outcomes = mutableListOf<String>()
        val recorder = recorder(outcomes)
        var frames = 0
        recorder.start(Long.MAX_VALUE, {
            frames++
            audio.isMicrophoneMute = true
            true
        }, { if (it) "accepted" else "blocked" })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, frames)
        assertEquals(listOf("blocked"), outcomes)
        audio.isMicrophoneMute = false
        recorder.start(Long.MAX_VALUE, { true }, { if (it) "accepted" else "blocked" })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("blocked", "accepted"), outcomes)
    }

    @Test fun cancelFromLastFrameCannotPublishOrEvaluateIntoReplacement() = withRecording {
        val outcomes = mutableListOf<String>()
        val recorder = recorder(outcomes)
        var evaluated = false
        recorder.start(Long.MAX_VALUE, {
            recorder.cancel()
            true
        }, { evaluated = true; "old" })
        recorder.start(Long.MAX_VALUE, { true }, { if (it) "new" else "error" })
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(evaluated)
        assertEquals(listOf("new"), outcomes)
    }

    @Test fun expiredAttemptCannotDeliverAQueuedSuccess() = withRecording {
        val outcomes = mutableListOf<String>()
        val recorder = recorder(outcomes)
        recorder.start(SystemClock.elapsedRealtime() + 100, { true }, { if (it) "accepted" else "error" })
        ShadowSystemClock.advanceBy(Duration.ofMillis(101))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("timeout"), outcomes)
    }

    private fun recorder(outcomes: MutableList<String>) = VoiceRecorder(
        16_000, Handler(Looper.getMainLooper()), { true }, outcomes::add,
        "timeout", "failure", 320, 8_000, worker = { it.run() }
    )

    private fun withRecording(test: (AudioManager) -> Unit) {
        val app = requireNotNull(AndroidContext.appInstance)
        val granted = app.checkSelfPermission(RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val audio = requireNotNull(app.getSystemService(AudioManager::class.java))
        val wasMuted = audio.isMicrophoneMute
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, count: Int, blocking: Boolean) = count
        })
        try {
            shadowOf(app).grantPermissions(RECORD_AUDIO)
            audio.isMicrophoneMute = false
            test(audio)
        } finally {
            ShadowAudioRecord.clearSource()
            audio.isMicrophoneMute = wasMuted
            if (!granted) shadowOf(app).denyPermissions(RECORD_AUDIO)
        }
    }
}
