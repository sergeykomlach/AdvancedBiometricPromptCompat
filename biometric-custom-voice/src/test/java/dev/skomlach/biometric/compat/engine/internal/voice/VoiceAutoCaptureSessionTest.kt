package dev.skomlach.biometric.compat.engine.internal.voice

import android.os.Bundle
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [29], manifest = org.robolectric.annotation.Config.NONE)
class VoiceAutoCaptureSessionTest {
    @Test
    fun enrollSessionWaitsForThreeSamplesBeforeReady() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(
            enroll = true,
            existingExtras = null,
            phrase = "open sesame",
            callback = callback,
            promptMessageResolver = ::renderPrompt
        )

        session.start()
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Accepted(
                sample = validSample(seed = 1),
                hadSpeechActivity = true
            ),
            nowMs = 1000L
        )
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Accepted(
                sample = validSample(seed = 2),
                hadSpeechActivity = true
            ),
            nowMs = 2000L
        )

        assertFalse(session.isReadyToStartAuth())
        assertEquals(2, session.collectedSampleCount())
        assertEquals(
            listOf(
                "ENROLL:1/3",
                "SPEECH_DETECTED",
                "PROCESSING",
                "ENROLL:2/3",
                "SPEECH_DETECTED",
                "PROCESSING",
                "ENROLL:3/3"
            ),
            callback.messages
        )

        session.onCaptureOutcome(
            VoiceCaptureOutcome.Accepted(
                sample = validSample(seed = 3),
                hadSpeechActivity = true
            ),
            nowMs = 3000L
        )

        assertTrue(session.isReadyToStartAuth())
        assertEquals(3, session.collectedSampleCount())
        assertEquals(0, callback.microphoneProbes)
        assertTrue(hasVoiceInput(session.preparedExtras()))
        assertEquals("open sesame", session.preparedExtras()?.getString(VOICE_EXTRA_PHRASE))
        assertEquals(
            listOf(
                "ENROLL:1/3",
                "SPEECH_DETECTED",
                "PROCESSING",
                "ENROLL:2/3",
                "SPEECH_DETECTED",
                "PROCESSING",
                "ENROLL:3/3",
                "SPEECH_DETECTED",
                "PROCESSING",
                "MATCHING"
            ),
            callback.messages
        )
    }

    @Test
    fun authSessionBecomesReadyAfterOneSample() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(
            enroll = false,
            existingExtras = Bundle(),
            phrase = null,
            callback = callback,
            promptMessageResolver = ::renderPrompt
        )

        session.start()
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Accepted(
                sample = validSample(seed = 7),
                hadSpeechActivity = true
            ),
            nowMs = 1000L
        )

        assertTrue(session.isReadyToStartAuth())
        assertEquals(1, session.collectedSampleCount())
        assertEquals(1, callback.microphoneProbes)
        assertTrue(hasVoiceInput(session.preparedExtras()))
        assertEquals(
            listOf("AUTH", "SPEECH_DETECTED", "PROCESSING", "MATCHING"),
            callback.messages
        )
    }

    @Test
    fun disposingDuringCaptureFeedbackStopsDeliveryAndClearsTheRecording() {
        val states = listOf(VoicePromptState.Matching, VoicePromptState.ProcessingCapture, VoicePromptState.SpeechDetected)
        for (closeAt in states) {
            val events = RecordingCallback()
            lateinit var session: VoiceAutoCaptureSession
            val callback = object : VoiceAutoCaptureSession.Callback by events {
                override fun onPromptUpdated(state: VoicePromptState, render: VoicePromptRender) {
                    events.onPromptUpdated(state, render)
                    if (state == closeAt) session.dispose()
                }
            }
            session = VoiceAutoCaptureSession(
                enroll = false, existingExtras = null, phrase = null, callback = callback,
                promptMessageResolver = ::renderPrompt
            )
            session.start(nowMs = 1000L)
            session.onCaptureOutcome(VoiceCaptureOutcome.Accepted(validSample(7), true), nowMs = 1100L)

            assertEquals(closeAt, events.lastState)
            assertEquals(0, events.readyCount)
            assertEquals(0, events.microphoneProbes)
            assertEquals(0, session.collectedSampleCount())
            assertFalse(session.isReadyToStartAuth())
            assertFalse(session.shouldContinueCapture())
        }
    }

    @Test
    fun recoverableErrorRepeatsCurrentSampleHelp() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(
            enroll = true,
            existingExtras = null,
            phrase = null,
            callback = callback,
            promptMessageResolver = ::renderPrompt
        )

        session.start()
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Rejected(
                decision = VoiceCaptureDecision(
                    acceptedSample = null,
                    rejectReason = VoiceCaptureRejectReason.NO_SPEECH,
                    qualityIssue = VoiceQualityIssue.SAMPLE_MISSING,
                    shouldNotifySpeechDetected = false,
                    hadSpeechActivity = false
                )
            ),
            nowMs = 1000L
        )

        assertEquals(
            listOf("ENROLL:1/3", "ENROLL:1/3\nNO_SPEECH"),
            callback.messages
        )
    }

    @Test
    fun sessionSurfacesCanonicalRenderedPromptPayloadAlongsideStateTransition() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(
            enroll = true,
            existingExtras = null,
            phrase = "open sesame",
            callback = callback,
            promptMessageResolver = ::renderPrompt
        )

        session.start()
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Rejected(
                decision = VoiceCaptureDecision(
                    acceptedSample = null,
                    rejectReason = VoiceCaptureRejectReason.NO_SPEECH,
                    qualityIssue = VoiceQualityIssue.SAMPLE_MISSING,
                    shouldNotifySpeechDetected = false,
                    hadSpeechActivity = false
                )
            ),
            nowMs = 1000L
        )

        assertEquals(
            listOf(
                VoicePromptUpdate(
                    state = VoicePromptState.EnrollInstruction(step = 1, total = 3, retryReason = null),
                    render = VoicePromptRender(
                        primaryMessage = "ENROLL:1/3",
                        secondaryMessage = null
                    )
                ),
                VoicePromptUpdate(
                    state = VoicePromptState.EnrollInstruction(
                        step = 1,
                        total = 3,
                        retryReason = VoiceRetryReason.NO_SPEECH
                    ),
                    render = VoicePromptRender(
                        primaryMessage = "ENROLL:1/3",
                        secondaryMessage = "NO_SPEECH"
                    )
                )
            ),
            callback.promptUpdates
        )
    }

    @Test
    fun acceptedEnrollCaptureAdvancesToNextInstructionState() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(
            enroll = true,
            existingExtras = null,
            phrase = "open sesame",
            callback = callback,
            sampleRateHz = 16_000,
            promptMessageResolver = ::renderPrompt
        )

        session.start()
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Accepted(
                sample = FloatArray(16_000),
                hadSpeechActivity = true
            ),
            nowMs = 1000L
        )

        assertEquals(1, session.collectedSampleCount())
        assertEquals(
            VoicePromptState.EnrollInstruction(step = 2, total = 3, retryReason = null),
            callback.lastState
        )
    }

    @Test
    fun sessionExposesOverallInactivityTimeoutSeparatelyFromCaptureWindow() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(
            enroll = false,
            existingExtras = null,
            phrase = null,
            callback = callback,
            promptMessageResolver = ::renderPrompt
        )

        session.start(nowMs = 1_000L)

        assertFalse(session.shouldEmitTimeoutOutcome(nowMs = 30_000L))
        assertTrue(session.shouldEmitTimeoutOutcome(nowMs = 31_001L))
    }

    @Test
    fun lockoutStopsCaptureBeforeDurableResultArrives() {
        val callback = RecordingCallback()
        lateinit var deliver: (AuthenticationResult) -> Unit
        val session = VoiceAutoCaptureSession(
            enroll = false,
            existingExtras = null,
            phrase = null,
            callback = callback,
            promptMessageResolver = ::renderPrompt,
            outcomePolicy = VoiceOutcomePolicy(maxSuspiciousCaptureAttempts = 1),
            onCaptureLockout = { deliver = it }
        )
        session.start(nowMs = 1_000L)
        session.onCaptureOutcome(
            VoiceCaptureOutcome.Rejected(
                VoiceCaptureDecision(null, VoiceCaptureRejectReason.QUALITY_ISSUE,
                    VoiceQualityIssue.SAMPLE_REPLAY_RISK, false, true)
            ),
            nowMs = 1_100L
        )
        assertFalse(session.shouldContinueCapture())
        assertEquals(listOf("AUTH"), callback.messages)

        deliver(AuthenticationResult(BiometricType.BIOMETRIC_VOICE,
            reason = AuthenticationFailureReason.LOCKED_OUT, description = "locked"))
        assertEquals(listOf("AUTH", "LOCKOUT", "error:locked"), callback.messages)
    }

    @Test
    fun suppliedAudioBecomesReadyOnlyWhenEnrollmentCheckAllowsStart() {
        val callerAudio = floatArrayOf(0.25f)
        val extras = Bundle().apply {
            putInt(VOICE_EXTRA_SAMPLE_RATE, 16_000)
            putFloatArray(VOICE_EXTRA_PCM_FLOAT, callerAudio)
        }
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(false, extras, null, callback)
        assertFalse(session.isReadyToStartAuth())
        session.start(1000L)
        session.start(1010L)
        assertTrue(session.isReadyToStartAuth())
        assertEquals(1, callback.readyCount)
        assertEquals(0, callback.microphoneProbes)
        assertFalse(session.shouldContinueCapture())
        session.dispose()
        assertFalse(session.isReadyToStartAuth())
        assertEquals(0.25f, callerAudio.single(), 0f)
    }

    @Test
    fun speechAndRepeatedShortSamplesCannotExtendDeadlineOrDeliverLateSuccess() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(false, null, null, callback,
            promptMessageResolver = ::renderPrompt)
        session.start(1000L)
        repeat(5) { index ->
            session.onCaptureOutcome(VoiceCaptureOutcome.Rejected(VoiceCaptureDecision(
                null, VoiceCaptureRejectReason.INCOMPLETE_SAMPLE, VoiceQualityIssue.SAMPLE_TOO_SHORT,
                false, true)), 6000L + 5000L * index)
        }
        assertFalse(session.shouldEmitTimeoutOutcome(30_999L))
        assertTrue(session.shouldEmitTimeoutOutcome(31_000L))
        session.onCaptureOutcome(VoiceCaptureOutcome.Accepted(validSample(7), true), 31_000L)
        session.onCaptureOutcome(VoiceCaptureOutcome.Timeout, 31_001L)
        assertEquals(listOf(AuthenticationFailureReason.TIMEOUT), callback.errors)
        assertEquals(0, callback.readyCount)
        assertFalse(session.shouldContinueCapture())
    }

    @Test
    fun recorderFailureEndsOnceWithoutCallingLockout() {
        val callback = RecordingCallback()
        val session = VoiceAutoCaptureSession(false, null, null, callback,
            promptMessageResolver = ::renderPrompt, onCaptureLockout = { error("Unexpected lockout") })
        session.start(1000L)
        repeat(4) {
            session.onCaptureOutcome(VoiceCaptureOutcome.Rejected(VoiceCaptureDecision(null,
                VoiceCaptureRejectReason.RECORDER_FAILURE, VoiceQualityIssue.NONE, false, false)), 1100L)
        }
        assertEquals(listOf(AuthenticationFailureReason.HARDWARE_UNAVAILABLE), callback.errors)
        assertFalse(session.shouldContinueCapture())
    }

    private fun validSample(seed: Int): FloatArray {
        return FloatArray(16_000) { index ->
            (0.21f * kotlin.math.sin((index + seed) / 9.0)).toFloat()
        }
    }

    private fun renderPrompt(state: VoicePromptState, phrase: CharSequence?): VoicePromptRender {
        return when (state) {
            is VoicePromptState.EnrollInstruction -> VoicePromptRender(
                primaryMessage = "ENROLL:${state.step}/${state.total}",
                secondaryMessage = state.retryReason?.name
            )

            is VoicePromptState.AuthInstruction -> VoicePromptRender(
                primaryMessage = "AUTH",
                secondaryMessage = state.retryReason?.name
            )

            VoicePromptState.Listening -> VoicePromptRender("LISTENING")
            VoicePromptState.SpeechDetected -> VoicePromptRender("SPEECH_DETECTED")
            VoicePromptState.ProcessingCapture -> VoicePromptRender("PROCESSING")
            VoicePromptState.Matching -> VoicePromptRender("MATCHING")
            VoicePromptState.Timeout -> VoicePromptRender("TIMEOUT")
            VoicePromptState.Lockout -> VoicePromptRender("LOCKOUT")
            VoicePromptState.Unavailable -> VoicePromptRender("UNAVAILABLE")
        }
    }

    private class RecordingCallback : VoiceAutoCaptureSession.Callback {
        val messages = mutableListOf<String>()
        val promptUpdates = mutableListOf<VoicePromptUpdate>()
        var lastState: VoicePromptState? = null

        override fun onHelp(message: CharSequence) {
            messages += message.toString()
        }

        override fun onPromptUpdated(state: VoicePromptState, render: VoicePromptRender) {
            lastState = state
            promptUpdates += VoicePromptUpdate(state, render)
            messages += render.asHelpMessage()
        }

        override fun onStateChanged(state: VoicePromptState) {
            lastState = state
        }

        var readyCount = 0
        var microphoneProbes = 0
        val errors = mutableListOf<AuthenticationFailureReason?>()

        override fun onReady(extras: Bundle) {
            readyCount++
        }

        override fun onMicrophoneReady(extras: Bundle) {
            microphoneProbes++
            onReady(extras)
        }

        override fun onError(result: AuthenticationResult) {
            messages += "error:${result.description}"
            errors += result.reason
        }

        override fun isPromptActive(): Boolean = true
    }

    private data class VoicePromptUpdate(
        val state: VoicePromptState,
        val render: VoicePromptRender
    )
}
