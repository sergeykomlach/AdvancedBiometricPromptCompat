package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.os.Handler
import android.os.SystemClock
import android.util.Size
import dev.skomlach.biometric.custom.face.tf.BuildConfig
import dev.skomlach.common.logging.LogCat

internal fun continuousFaceFocus(minDistance: Float?, modes: IntArray?): Int? {
    if (modes == null || (minDistance != null && (!minDistance.isFinite() || minDistance <= 0))) return null
    return when {
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in modes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in modes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        else -> null
    }
}

internal class FaceCameraOptions(val focusMode: Int?, val meterFocus: Boolean, val meterExposure: Boolean)

internal fun faceCameraOptions(
    trusted: Boolean, focusMode: Int?, afRegions: Int?, aeRegions: Int?
): FaceCameraOptions? {
    if (!trusted) return null
    val meterExposure = (aeRegions ?: 0) > 0
    if (focusMode == null && !meterExposure) return null
    return FaceCameraOptions(focusMode, focusMode != null && (afRegions ?: 0) > 0, meterExposure)
}

/** Ignore late results from replaced requests and the one-shot AF trigger. */
internal class FacePreviewRecovery {
    @Volatile private var sequence = -1
    private var failures = 0

    fun submitted(id: Int) {
        failures = 0
        sequence = id
    }

    fun completed(id: Int) {
        if (id == sequence) failures = 0
    }

    fun failed(id: Int): Boolean {
        if (id < 0 || id != sequence) return false
        failures++
        if (failures < 3) return false
        sequence = -1
        return true
    }
}

/** Only trade up from a small 4:3 stream if Camera2 reports no frame-rate cost. */
internal fun detailedFacePreview(sizes: List<Size>, base: Size, durationNs: (Size) -> Long): Size {
    if (minOf(base.width, base.height) != 720 || maxOf(base.width, base.height) != 960) return base
    val larger = sizes.filter { size ->
        size.width.toLong() * base.height == size.height.toLong() * base.width &&
            maxOf(size.width, size.height) in 1200..1440
    }.minByOrNull { it.width } ?: return base
    return try {
        val original = durationNs(base)
        val detail = durationNs(larger)
        if (original > 0 && detail in 1..minOf(original, 33_334_000L)) larger else base
    } catch (_: RuntimeException) {
        base
    }
}

// Replacing a repeating request may stop the previous stream before the HAL rejects the new one.
// Restore once. A failure of the baseline request must reach the current capture's error path.
internal inline fun tryFaceMetering(restore: () -> Unit, submit: () -> Unit): Boolean = try {
    submit()
    true
} catch (_: Exception) {
    restore()
    false
}

/** Optional controls bound to a single repeating request. Never used to decide liveness. */
internal class FaceCameraControls(
    private val session: CameraCaptureSession,
    private val handler: Handler,
    private val request: CaptureRequest.Builder,
    private val options: FaceCameraOptions,
    info: CameraCharacteristics,
    stabilize: Boolean,
    private val restore: (FaceCameraControls) -> Unit
) {
    private val state = FaceMeteringState()
    private val active = info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?.let {
        Rect(0, 0, it.width(), it.height())
    }
    private var crop = active
    private var enabled = true
    private val callback = FaceCameraWarmup(
        this, if (stabilize && options.focusMode != null) FaceStartupStability() else null
    ) {
        if (enabled) {
            enabled = false
            restore(this)
        }
    }
    private var samples = 0
    private var searching = 0
    private var focused = 0
    private var adjustments = 0

    fun start(): FaceCameraWarmup {
        options.focusMode?.let { request.set(CaptureRequest.CONTROL_AF_MODE, it) }
        callback.repeatPreview(session, request.build(), handler)
        return callback
    }

    fun onResult(result: CaptureResult): Int? {
        val af = if (options.focusMode != null) result[CaptureResult.CONTROL_AF_STATE] else null
        if (BuildConfig.DEBUG && af != null) {
            samples++
            if (isFocusUnsettled(af)) searching++
            if (af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) focused++
        }
        if (options.focusMode != null) state.focus(af, SystemClock.elapsedRealtime())
        crop = result[CaptureResult.SCALER_CROP_REGION]?.takeUnless { it.isEmpty } ?: active
        return af
    }

    fun report() {
        if (BuildConfig.DEBUG) LogCat.log("FaceTF",
            "Camera AF mode=${options.focusMode} samples=$samples focused=$focused unsettled=$searching adjustments=$adjustments")
    }

    fun initialScan(): Boolean = state.initialScan(SystemClock.elapsedRealtime())

    // Called on the same handler as onResult. Region changes require two consistent detections.
    fun onFace(face: Rect?, width: Int, height: Int, rotation: Int) {
        if (!enabled) return
        val bounds = crop ?: return
        val area = face?.let { faceMeteringRect(it, width, height, rotation, bounds) }
        val change = state.update(area, SystemClock.elapsedRealtime()) ?: return
        enabled = tryFaceMetering(restore = { restore(this) }) {
            if (change == MeteringChange.REFOCUS) {
                request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                session.capture(request.build(), callback, handler)
                request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            } else if (options.meterFocus || options.meterExposure) {
                val region = if (area == null) null else arrayOf(
                    MeteringRectangle(area, MeteringRectangle.METERING_WEIGHT_MAX)
                )
                if (options.meterFocus) request.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                if (options.meterExposure) request.set(CaptureRequest.CONTROL_AE_REGIONS, region)
                callback.repeatPreview(session, request.build(), handler)
            } else return
            adjustments++
        }
    }
}
