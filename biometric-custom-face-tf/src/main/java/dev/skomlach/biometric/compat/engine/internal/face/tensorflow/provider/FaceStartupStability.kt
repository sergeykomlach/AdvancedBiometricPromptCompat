package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Rect
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * One opening of a moving lens. ML Kit keeps feeding metering while the image settles.
 * Once an image reaches the matcher, later lens movement must never hide a PAD vote.
 */
internal class FaceStartupStability {
    private var startMs = 0L
    private var samples = 0
    private var firstSampleMs = 0L
    private var lastTimestampNs = 0L
    private var width = 0
    private var height = 0
    private var brightness = 0
    @Volatile var complete = false
        private set

    // Camera callbacks can run ahead of ML Kit. Retain only the timestamps of settled
    // exposures for about a second at 30 fps, never images or CaptureResult objects.
    private val settled = LongArray(32)
    private var index = 0

    fun start(nowMs: Long) {
        startMs = nowMs
    }

    @Synchronized fun record(timestampNs: Long?, ready: Boolean) {
        settled[index] = if (ready && timestampNs != null) timestampNs else 0L
        index = (index + 1) % settled.size
    }

    fun interrupt() {
        samples = 0
    }

    // Serialized with image delivery by RealCameraProvider. The deadline includes AE/AWB warmup.
    fun accepts(timestampNs: Long, nowMs: Long, face: Rect?, luma: Int?): Boolean {
        if (complete) return true
        if (nowMs - startMs >= 1500L) {
            complete = true
            return true
        }
        // Keep ambiguous scenes out of the enrollment hint timer until all frames are delivered.
        if (face == null || luma == null || timestampNs <= lastTimestampNs ||
            !synchronized(this) { timestampNs in settled }) {
            interrupt()
            return false
        }
        lastTimestampNs = timestampNs
        // Compare against the first sample so gradual drift cannot look like a stable run.
        if (samples == 0 || abs(luma - brightness) > 12 ||
            abs(face.width() - width) > width / 10 || abs(face.height() - height) > height / 10) {
            width = face.width()
            height = face.height()
            brightness = luma
            firstSampleMs = nowMs
            samples = 1
            return false
        }
        samples++
        complete = samples >= 3 && nowMs - firstSampleMs >= 250L
        return complete
    }
}

/** Sample the central half of the native Y plane without consuming the camera buffer. */
internal fun sampleFaceLuma(buffer: ByteBuffer, rowStride: Int, box: Rect): Int? {
    if (box.isEmpty || box.left < 0 || box.top < 0 || rowStride < box.right ||
        (box.bottom - 1L) * rowStride + box.right > buffer.remaining()) return null
    val base = buffer.position()
    var sum = 0
    for (row in 0 until 8) {
        val y = box.top + (9 + row * 2) * box.height() / 32
        for (col in 0 until 8) {
            val x = box.left + (9 + col * 2) * box.width() / 32
            sum += buffer.get(base + y * rowStride + x).toInt() and 255
        }
    }
    return sum / 64
}
