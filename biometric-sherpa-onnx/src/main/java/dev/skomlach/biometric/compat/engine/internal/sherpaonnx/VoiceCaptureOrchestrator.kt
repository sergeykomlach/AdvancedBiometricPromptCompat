package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import android.os.Handler
import dev.skomlach.biometric.compat.custom.PcmFrameResult
import dev.skomlach.biometric.compat.custom.VoiceRecorder
import dev.skomlach.biometric.compat.custom.newSoftwareBiometricWorker
import dev.skomlach.biometric.compat.custom.readPcmFrame
import java.util.concurrent.Executor

internal sealed interface VoiceCaptureOutcome {
    data class Accepted(
        val sample: FloatArray,
        val hadSpeechActivity: Boolean
    ) : VoiceCaptureOutcome

    data class Rejected(
        val decision: VoiceCaptureDecision
    ) : VoiceCaptureOutcome

    data object Timeout : VoiceCaptureOutcome
}

internal class VoiceCaptureOrchestrator(
    private val sampleRateHz: Int,
    mainHandler: Handler,
    isPromptActive: () -> Boolean,
    onOutcome: (VoiceCaptureOutcome) -> Unit,
    streamChunkSize: Int = DEFAULT_STREAM_CHUNK_SIZE,
    maxCaptureWindowMs: Long = DEFAULT_MAX_CAPTURE_WINDOW_MS,
    worker: Executor = recorderWorker
) {
    private val recorder = VoiceRecorder(
        sampleRateHz, mainHandler, isPromptActive, onOutcome, VoiceCaptureOutcome.Timeout,
        recorderFailureOutcome(), streamChunkSize, maxCaptureWindowMs, worker
    )

    fun start(sessionDeadlineMs: Long = Long.MAX_VALUE) {
        val chunks = ArrayList<FloatArray>()
        val detector = VoiceStreamingDetector(sampleRateHz = sampleRateHz)
        var detection = VoiceStreamingDetection(false, false, null, null)
        recorder.start(sessionDeadlineMs, onFrame = { chunk ->
            chunks += chunk
            detection = detector.detect(chunks, materializeActiveSample = false, includeNoiseContext = true)
            detection.isComplete
        }, evaluate = { recorded ->
            if (!recorded) {
                recorderFailureOutcome(hadSpeechActivity = detection.detectedSpeech)
            } else {
                if (detection.detectedSpeech && !detection.isComplete) {
                    detection = detector.detect(chunks, includeNoiseContext = true)
                }
                decideVoiceCaptureSample(detection, sampleRateHz).toOutcome()
            }
        })
    }

    fun cancel() = recorder.cancel()

    private fun VoiceCaptureDecision.toOutcome(): VoiceCaptureOutcome {
        acceptedSample?.let {
            return VoiceCaptureOutcome.Accepted(
                sample = it,
                hadSpeechActivity = hadSpeechActivity
            )
        }
        return VoiceCaptureOutcome.Rejected(this)
    }

    private fun recorderFailureOutcome(hadSpeechActivity: Boolean = false): VoiceCaptureOutcome.Rejected {
        return VoiceCaptureOutcome.Rejected(
            VoiceCaptureDecision(
                acceptedSample = null,
                rejectReason = VoiceCaptureRejectReason.RECORDER_FAILURE,
                qualityIssue = VoiceQualityIssue.NONE,
                shouldNotifySpeechDetected = false,
                hadSpeechActivity = hadSpeechActivity
            )
        )
    }

    private companion object {
        val recorderWorker = newSoftwareBiometricWorker("VoiceCaptureRecorder")
        const val DEFAULT_STREAM_CHUNK_SIZE = 320
        const val DEFAULT_MAX_CAPTURE_WINDOW_MS = 8_000L
    }
}

// Preserve the original Java-callable frame reader and its result type.
internal enum class VoicePcmFrameResult { COMPLETE, STOPPED, FAILED }

/** Fill one VAD window regardless of the AudioRecord buffer size or short reads. */
internal inline fun readVoicePcmFrame(
    window: ShortArray,
    canRead: () -> Boolean,
    read: (ShortArray, Int, Int) -> Int
): VoicePcmFrameResult = when (readPcmFrame(window, canRead, read)) {
    PcmFrameResult.COMPLETE -> VoicePcmFrameResult.COMPLETE
    PcmFrameResult.STOPPED -> VoicePcmFrameResult.STOPPED
    PcmFrameResult.FAILED -> VoicePcmFrameResult.FAILED
}

