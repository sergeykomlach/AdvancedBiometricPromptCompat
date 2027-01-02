package dev.skomlach.biometric.compat.custom

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import dev.skomlach.common.network.TrustedTimeProvider
import androidx.annotation.RestrictTo
import dev.skomlach.biometric.compat.utils.SensorCaptureCheck
import dev.skomlach.biometric.compat.utils.SensorPrivacyCheck
import dev.skomlach.common.misc.ExecutorHelper
import java.util.concurrent.Executor

/** Shared microphone ownership and PCM delivery. Each provider owns its detector and matching policy. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal class VoiceRecorder<T : Any>(
    private val sampleRateHz: Int,
    private val mainHandler: Handler,
    private val isPromptActive: () -> Boolean,
    private val onOutcome: (T) -> Unit,
    private val timeout: T,
    private val failure: T,
    private val streamChunkSize: Int,
    private val maxCaptureWindowMs: Long,
    private val worker: Executor
) {
    private class Capture(val sessionDeadlineMs: Long) {
        // The source deadline is in Android elapsed time. Keep that upper bound as well.
        private val window = TrustedTimeProvider.deadline(sessionDeadlineMs - SystemClock.elapsedRealtime())
        fun remainingMillis() = minOf(window.remainingMillis(), sessionDeadlineMs - SystemClock.elapsedRealtime())

        val work = SoftwareBiometricWorkSession()
        lateinit var deadline: Runnable
        var lifetime: VoiceRecordingLifetime? = null
    }

    @Volatile
    private var activeCapture: Capture? = null

    /** Both frame handling and final evaluation run on the worker, outside the ownership lock. */
    @JvmSynthetic
    fun start(sessionDeadlineMs: Long, onFrame: (FloatArray) -> Boolean, evaluate: (Boolean) -> T) {
        if (!isPromptActive()) return
        val capture = synchronized(this) {
            if (activeCapture != null) return
            Capture(sessionDeadlineMs).also {
                it.deadline = Runnable { finish(it, timeout) }
                activeCapture = it
            }
        }
        val remainingMs = capture.remainingMillis()
        if (remainingMs <= 0L || !mainHandler.postDelayed(capture.deadline,
                minOf(remainingMs, maxCaptureWindowMs + CAPTURE_CLEANUP_GRACE_MS))) {
            finish(capture, timeout)
            return
        }
        if (activeCapture !== capture) {
            mainHandler.removeCallbacks(capture.deadline)
            return
        }
        val queued = capture.work.enqueueCapture(worker) {
            val outcome = try {
                val recorded = record(capture, onFrame)
                if (activeCapture !== capture) return@enqueueCapture
                evaluate(recorded)
            } catch (_: Exception) {
                failure
            }
            dispatch(capture, outcome)
        }
        if (!queued) dispatch(capture, failure)
    }

    @JvmSynthetic
    fun cancel() {
        activeCapture?.let { finish(it, null) }
    }

    private fun finish(capture: Capture, outcome: T?) {
        val lifetime = synchronized(this) {
            if (activeCapture !== capture) return
            activeCapture = null
            capture.lifetime
        }
        mainHandler.removeCallbacks(capture.deadline)
        capture.work.cancel()
        if (lifetime != null && lifetime.isActive) ExecutorHelper.startOnBackground { lifetime.cancel() }
        if (outcome != null && isPromptActive()) {
            onOutcome(if (capture.remainingMillis() <= 0L) timeout else outcome)
        }
    }

    private fun dispatch(capture: Capture, outcome: T) {
        if (activeCapture === capture) mainHandler.post { finish(capture, outcome) }
    }

    @SuppressLint("MissingPermission") // isRecordingBlocked checks the current RECORD_AUDIO grant.
    private fun record(capture: Capture, onFrame: (FloatArray) -> Boolean): Boolean {
        fun ownsCapture() = activeCapture === capture && isPromptActive() &&
            capture.remainingMillis() > 0L
        if (!ownsCapture() || SensorPrivacyCheck.isRecordingBlocked(null)) return false
        val minBufferSize = AudioRecord.getMinBufferSize(
            sampleRateHz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferSize <= 0 || !ownsCapture()) return false
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC, sampleRateHz, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBufferSize, sampleRateHz)
        )
        val lifetime = VoiceRecordingLifetime(
            startRecording = recorder::startRecording,
            stopRecording = { runCatching { recorder.stop() } },
            releaseRecorder = { runCatching { recorder.release() } }
        )
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return false
            synchronized(this) {
                if (activeCapture !== capture) return false
                capture.lifetime = lifetime
            }
            val buffer = ShortArray(streamChunkSize)
            val privacy = SensorCaptureCheck { SensorPrivacyCheck.isRecordingBlocked(recorder) }
            val recording = TrustedTimeProvider.deadline(maxCaptureWindowMs)
            fun canRead() = ownsCapture() && lifetime.isActive && recording.remainingMillis() > 0L
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            if (SensorPrivacyCheck.isRecordingBlocked(null) || !canRead() || !lifetime.start() ||
                recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING
            ) {
                return false
            }
            while (true) {
                when (readPcmFrame(buffer, ::canRead, recorder::read)) {
                    PcmFrameResult.STOPPED -> break
                    PcmFrameResult.FAILED -> return false
                    PcmFrameResult.COMPLETE -> Unit
                }
                if (privacy.blocksFrame() || !ownsCapture()) return false
                val chunk = FloatArray(buffer.size) { buffer[it] / PCM_SCALE }
                if (onFrame(chunk)) break
            }
            // A short final utterance can finish before the next periodic check.
            return ownsCapture() && lifetime.isActive && !SensorPrivacyCheck.isRecordingBlocked(recorder)
        } finally {
            lifetime.finish()
        }
    }

    private companion object {
        const val CAPTURE_CLEANUP_GRACE_MS = 1_000L
        const val PCM_SCALE = 32768f
    }
}

/** Stop may unblock a read, but only the recording worker may release its recorder. */
internal class VoiceRecordingLifetime(
    private val startRecording: () -> Unit,
    private val stopRecording: () -> Unit,
    private val releaseRecorder: () -> Unit
) {
    @Volatile
    private var cancelled = false
    @Volatile
    private var finished = false
    private var started = false

    @get:JvmSynthetic
    val isActive: Boolean get() = !cancelled && !finished

    @JvmSynthetic
    @Synchronized
    fun start(): Boolean {
        if (!isActive) return false
        started = true
        startRecording()
        return true
    }

    @JvmSynthetic
    @Synchronized
    fun cancel() {
        cancelled = true
        stopIfStarted()
    }

    /** Called in the worker's finally block, after its last read has returned. */
    @JvmSynthetic
    @Synchronized
    fun finish() {
        if (finished) return
        finished = true
        try {
            stopIfStarted()
        } finally {
            releaseRecorder()
        }
    }

    private fun stopIfStarted() {
        if (!started) return
        started = false
        stopRecording()
    }
}

internal enum class PcmFrameResult { COMPLETE, STOPPED, FAILED }

/** Fill one VAD window regardless of the AudioRecord buffer size or short reads. */
@JvmSynthetic
internal inline fun readPcmFrame(
    window: ShortArray,
    canRead: () -> Boolean,
    read: (ShortArray, Int, Int) -> Int
): PcmFrameResult {
    var filled = 0
    while (filled < window.size) {
        if (!canRead()) return PcmFrameResult.STOPPED
        val count = read(window, filled, window.size - filled)
        if (count !in 1..(window.size - filled)) return PcmFrameResult.FAILED
        filled += count
    }
    return PcmFrameResult.COMPLETE
}
