package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import kotlin.math.abs
import kotlin.math.roundToInt

/** Undo the clockwise rotation given to ML Kit. The YUV stream is unmirrored. */
internal fun nativeFaceBounds(face: Rect, width: Int, height: Int, rotation: Int): Rect? {
    if (face.isEmpty || face.left < 0 || face.top < 0) return null
    val swapAxes = rotation == 90 || rotation == 270
    val uprightWidth = if (swapAxes) height else width
    val uprightHeight = if (swapAxes) width else height
    if (face.right > uprightWidth || face.bottom > uprightHeight) return null

    return when (rotation) {
        0 -> Rect(face)
        90 -> Rect(face.top, height - face.right, face.bottom, height - face.left)
        180 -> Rect(width - face.right, height - face.bottom, width - face.left, height - face.top)
        270 -> Rect(width - face.bottom, face.left, width - face.top, face.right)
        else -> null
    }
}

internal enum class MeteringChange { METER, CLEAR, REFOCUS }

/** Confined to one camera handler. Do not chase detector jitter or lock the lens on a transient face. */
internal class FaceMeteringState {
    private var previous: Rect? = null
    private var target: Rect? = null
    private var lastSeen = 0L
    private var lastChange: Long? = null
    private var started: Long? = null
    private var scanning = false
    private var searchingSince: Long? = null
    private var retries = 0

    fun focus(state: Int?, now: Long) {
        if (started == null) started = now
        scanning = state == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN ||
            state == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
        searchingSince = if (isFocusUnsettled(state)) searchingSince ?: now else null
    }

    // Some front lenses scan for over a second after opening. Only delay the hint, never inference.
    fun initialScan(now: Long): Boolean = scanning && started?.let { now - it < 2000L } == true

    fun update(area: Rect?, now: Long): MeteringChange? {
        val prior = previous
        previous = area
        if (area == null) {
            if (target == null || now - lastSeen < 600) return null
            target = null
            lastChange = now
            return MeteringChange.CLEAR
        }
        val stable = prior != null && now - lastSeen <= 500 && area.closeTo(prior)
        lastSeen = now
        if (!stable || lastChange?.let { now - it < 750 } == true) return null
        if (target?.let { area.closeTo(it) } != true) {
            target = area
            lastChange = now
            return MeteringChange.METER
        }
        // A single CANCEL restarts passive continuous AF. Never leave START in a repeating request.
        val since = searchingSince ?: return null
        val recoveryDelay = if (scanning) 2000L else 1200L
        if (retries >= 2 || now - maxOf(since, lastChange ?: since) < recoveryDelay) return null
        lastChange = now
        retries++
        return MeteringChange.REFOCUS
    }

    private fun Rect.closeTo(other: Rect): Boolean =
        abs(centerX() - other.centerX()) <= other.width() / 4 &&
            abs(centerY() - other.centerY()) <= other.height() / 4 &&
            abs(width() - other.width()) <= other.width() / 3 &&
            abs(height() - other.height()) <= other.height() / 3
}

internal fun isFocusUnsettled(state: Int?): Boolean = when (state) {
    CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN,
    CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> true
    else -> false
}

/** Meter the central two thirds of the face inside the stream's visible sensor crop. */
internal fun faceMeteringRect(face: Rect, width: Int, height: Int, rotation: Int, crop: Rect): Rect? {
    if (crop.isEmpty || crop.left < 0 || crop.top < 0) return null
    val raw = nativeFaceBounds(face, width, height, rotation) ?: return null
    // Camera2 center-crops when the output aspect differs from SCALER_CROP_REGION.
    val scale = minOf(crop.width().toDouble() / width, crop.height().toDouble() / height)
    val originX = crop.left + (crop.width() - width * scale) / 2
    val originY = crop.top + (crop.height() - height * scale) / 2
    val insetX = raw.width() / 6.0
    val insetY = raw.height() / 6.0
    return Rect(
        (originX + (raw.left + insetX) * scale).roundToInt().coerceAtLeast(crop.left),
        (originY + (raw.top + insetY) * scale).roundToInt().coerceAtLeast(crop.top),
        (originX + (raw.right - insetX) * scale).roundToInt().coerceAtMost(crop.right),
        (originY + (raw.bottom - insetY) * scale).roundToInt().coerceAtMost(crop.bottom)
    ).takeUnless { it.isEmpty }
}
