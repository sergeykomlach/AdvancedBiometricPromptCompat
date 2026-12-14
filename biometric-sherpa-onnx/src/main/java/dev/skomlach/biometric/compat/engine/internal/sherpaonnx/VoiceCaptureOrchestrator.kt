package dev.skomlach.biometric.compat.engine.internal.sherpaonnx

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import dev.skomlach.biometric.compat.custom.newSoftwareBiometricWorker
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.Executor
import kotlin.math.max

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
    private val mainHandler: Handler,
    private val isPromptActive: () -> Boolean,
    private val onOutcome: (VoiceCaptureOutcome) -> Unit,
    private val streamChunkSize: Int = DEFAULT_STREAM_CHUNK_SIZE,
    private val maxCaptureWindowMs: Long = DEFAULT_MAX_CAPTURE_WINDOW_MS,
    private val worker: Executor = recorderWorker
) {
    private class Capture(val sessionDeadlineMs: Long) {
        val work = SoftwareBiometricWorkSession()
        lateinit var deadline: Runnable
    }

    @Volatile
    private var activeCapture: Capture? = null
    private var recordingLifetime: VoiceRecordingLifetime? = null

    @Synchronized
    fun start(sessionDeadlineMs: Long = Long.MAX_VALUE) {
        if (activeCapture != null || !isPromptActive()) {
            return
        }
        val remainingMs = sessionDeadlineMs - SystemClock.elapsedRealtime()
        if (remainingMs <= 0L) {
            onOutcome(VoiceCaptureOutcome.Timeout)
            return
        }
        val capture = Capture(sessionDeadlineMs).also { activeCapture = it }
        capture.deadline = Runnable { finish(capture, VoiceCaptureOutcome.Timeout, stopRecording = true) }
        // Leave time for the final audio chunk and recorder cleanup on the normal path.
        mainHandler.postDelayed(capture.deadline, minOf(remainingMs, maxCaptureWindowMs + CAPTURE_CLEANUP_GRACE_MS))
        val queued = capture.work.enqueueCapture(worker) {
            try {
                record(capture)
            } catch (_: Exception) {
                dispatch(capture, recorderFailureOutcome())
            }
        }
        if (!queued) dispatch(capture, recorderFailureOutcome())
    }

    private fun record(capture: Capture) {
        if (activeCapture !== capture) return
        if (!isPromptActive()) {
            dispatch(capture, recorderFailureOutcome())
            return
        }

        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferSize <= 0) {
            dispatch(capture, recorderFailureOutcome())
            return
        }

        val audioRecord = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBufferSize, sampleRateHz)
            )
        }.getOrNull()
        if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { audioRecord?.release() }
            dispatch(capture, recorderFailureOutcome())
            return
        }

        val lifetime = VoiceRecordingLifetime(
            startRecording = audioRecord::startRecording,
            stopRecording = { runCatching { audioRecord.stop() } },
            releaseRecorder = { runCatching { audioRecord.release() } }
        )
        val admitted = synchronized(this) {
            if (activeCapture !== capture) false else {
                recordingLifetime = lifetime
                true
            }
        }
        if (!admitted) {
            lifetime.finish()
            return
        }
        val shortBuffer = ShortArray(streamChunkSize)
        val chunks = ArrayList<FloatArray>()
        val detector = VoiceStreamingDetector(sampleRateHz = sampleRateHz)
        var detection = VoiceStreamingDetection(false, false, null, null)
        var captureFailed = false
        val readDeadlineMs = minOf(capture.sessionDeadlineMs, SystemClock.elapsedRealtime() + maxCaptureWindowMs)
        fun canRead() = activeCapture === capture && lifetime.isActive && isPromptActive() &&
            SystemClock.elapsedRealtime() < readDeadlineMs

        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            if (activeCapture !== capture || SystemClock.elapsedRealtime() >= readDeadlineMs || !lifetime.start()) return
            while (true) {
                when (readVoicePcmFrame(shortBuffer, ::canRead, audioRecord::read)) {
                    VoicePcmFrameResult.STOPPED -> break
                    VoicePcmFrameResult.FAILED -> {
                        captureFailed = true
                        break
                    }
                    VoicePcmFrameResult.COMPLETE -> Unit
                }
                val chunk = FloatArray(shortBuffer.size) { index ->
                    (shortBuffer[index] / PCM_SCALE).coerceIn(-1f, 1f)
                }
                chunks += chunk

                detection = detector.detect(chunks, materializeActiveSample = false, includeNoiseContext = true)
                if (detection.isComplete) {
                    break
                }
            }
        } catch (_: Throwable) {
            captureFailed = true
        } finally {
            lifetime.finish()
        }

        val outcome = if (captureFailed) {
            recorderFailureOutcome(hadSpeechActivity = detection.detectedSpeech)
        } else {
            if (detection.detectedSpeech && !detection.isComplete) {
                detection = detector.detect(chunks, includeNoiseContext = true)
            }
            decideVoiceCaptureSample(detection, sampleRateHz).toOutcome()
        }
        dispatch(capture, outcome)
    }

    fun cancel() {
        activeCapture?.let { finish(it, outcome = null, stopRecording = true) }
    }

    private fun finish(capture: Capture, outcome: VoiceCaptureOutcome?, stopRecording: Boolean) {
        val lifetime = synchronized(this) {
            if (activeCapture !== capture) return
            activeCapture = null
            recordingLifetime.also { recordingLifetime = null }
        }
        mainHandler.removeCallbacks(capture.deadline)
        capture.work.cancel()
        if (stopRecording && lifetime != null) ExecutorHelper.startOnBackground { lifetime.cancel() }
        if (outcome != null && isPromptActive()) onOutcome(outcome)
    }

    private fun dispatch(capture: Capture, outcome: VoiceCaptureOutcome) {
        if (activeCapture === capture) mainHandler.post { finish(capture, outcome, stopRecording = false) }
    }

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
        const val CAPTURE_CLEANUP_GRACE_MS = 1_000L
        const val PCM_SCALE = 32768f
    }
}

internal enum class VoicePcmFrameResult { COMPLETE, STOPPED, FAILED }

/** Fill one VAD window regardless of the AudioRecord buffer size or short reads. */
internal inline fun readVoicePcmFrame(
    window: ShortArray,
    canRead: () -> Boolean,
    read: (ShortArray, Int, Int) -> Int
): VoicePcmFrameResult {
    var filled = 0
    while (filled < window.size) {
        if (!canRead()) return VoicePcmFrameResult.STOPPED
        val count = read(window, filled, window.size - filled)
        if (count <= 0) return VoicePcmFrameResult.FAILED
        filled += count
    }
    return VoicePcmFrameResult.COMPLETE
}

