package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs

internal const val INTEL_FACE_ALIGNMENT_SIZE = 128

private const val MAX_RMS_RESIDUAL = 0.065 * INTEL_FACE_ALIGNMENT_SIZE
private const val MAX_LANDMARK_RESIDUAL = 0.11 * INTEL_FACE_ALIGNMENT_SIZE
private const val MAX_OUTPUT_PADDING = 0.10 * INTEL_FACE_ALIGNMENT_SIZE
private const val FRAME_EDGE_EPSILON = 1e-6

// OpenVINO face-reidentification-retail-0095 reference grid. Left/right here mean image sides.
// https://docs.openvino.ai/2023.3/omz_models_model_face_reidentification_retail_0095.html
private val reference = listOf(
    IntelFacePoint(0.31556875000000000, 0.4615741071428571),
    IntelFacePoint(0.68262291666666670, 0.4615741071428571),
    IntelFacePoint(0.50026249999999990, 0.6405053571428571),
    IntelFacePoint(0.34947187500000004, 0.8246919642857142),
    IntelFacePoint(0.65343645833333330, 0.8246919642857142)
).map { IntelFacePoint(it.x * INTEL_FACE_ALIGNMENT_SIZE, it.y * INTEL_FACE_ALIGNMENT_SIZE) }

// The central region must be fully visible. Only the outer border may contain padding.
private val visibleEdge = INTEL_FACE_ALIGNMENT_SIZE - MAX_OUTPUT_PADDING
private val unpaddedCorners = listOf(
    IntelFacePoint(MAX_OUTPUT_PADDING, MAX_OUTPUT_PADDING),
    IntelFacePoint(visibleEdge, MAX_OUTPUT_PADDING),
    IntelFacePoint(MAX_OUTPUT_PADDING, visibleEdge),
    IntelFacePoint(visibleEdge, visibleEdge)
)

internal data class IntelFacePoint(val x: Double, val y: Double)

/** Maps source pixels to output pixels by a translation, rotation and uniform positive scale. */
internal class IntelFaceTransform(
    private val real: Double,
    private val imaginary: Double,
    private val offsetX: Double,
    private val offsetY: Double
) {
    fun map(source: IntelFacePoint): IntelFacePoint = IntelFacePoint(
        real * source.x - imaginary * source.y + offsetX,
        imaginary * source.x + real * source.y + offsetY
    )

    fun canRenderCrop(frameWidth: Int, frameHeight: Int): Boolean {
        val determinant = real * real + imaginary * imaginary
        if (!determinant.isFinite() || determinant <= 0.0) return false
        return unpaddedCorners.all { corner ->
            val x = corner.x - offsetX
            val y = corner.y - offsetY
            val sourceX = (real * x + imaginary * y) / determinant
            val sourceY = (-imaginary * x + real * y) / determinant
            sourceX in -FRAME_EDGE_EPSILON..(frameWidth + FRAME_EDGE_EPSILON) &&
                sourceY in -FRAME_EDGE_EPSILON..(frameHeight + FRAME_EDGE_EPSILON)
        }
    }

    fun toMatrix(): Matrix = Matrix().apply {
        setValues(floatArrayOf(
            real.toFloat(), -imaginary.toFloat(), offsetX.toFloat(),
            imaginary.toFloat(), real.toFloat(), offsetY.toFloat(),
            0f, 0f, 1f
        ))
    }
}

/** The landmarks and bitmap must refer to the same upright, unmirrored camera frame. */
internal fun alignIntelFace(bitmap: Bitmap, face: Face): Bitmap? {
    if (bitmap.isRecycled) return null
    val observed = readIntelFaceLandmarks { type ->
        face.getLandmark(type)?.position?.let { IntelFacePoint(it.x.toDouble(), it.y.toDouble()) }
    } ?: return null
    val transform = fitIntelFaceAlignment(observed, bitmap.width, bitmap.height, face.headEulerAngleY)
        ?: return null
    val aligned = createBitmap(INTEL_FACE_ALIGNMENT_SIZE, INTEL_FACE_ALIGNMENT_SIZE, Bitmap.Config.ARGB_8888)
    try {
        Canvas(aligned).apply {
            drawColor(Color.BLACK)
            drawBitmap(bitmap, transform.toMatrix(), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return aligned
    } catch (error: Throwable) {
        aligned.recycle()
        throw error
    }
}

internal fun readIntelFaceLandmarks(position: (Int) -> IntelFacePoint?): List<IntelFacePoint?>? {
    val rightEye = position(FaceLandmark.RIGHT_EYE) ?: return null
    val leftEye = position(FaceLandmark.LEFT_EYE) ?: return null
    val nose = position(FaceLandmark.NOSE_BASE) ?: return null
    val rightMouth = position(FaceLandmark.MOUTH_RIGHT)
    val leftMouth = position(FaceLandmark.MOUTH_LEFT)
    if (rightMouth == null && leftMouth == null) return null

    // Some ML Kit builds emit image-side labels despite the documented anatomical labels.
    // Normalize both pairs together using the nose beneath the eye line, independent of roll.
    val noseDepth = nose.depthBelowEyeLine(rightEye, leftEye.x - rightEye.x, leftEye.y - rightEye.y)
    return when {
        noseDepth > 0.0 -> listOf(rightEye, leftEye, nose, rightMouth, leftMouth)
        noseDepth < 0.0 -> listOf(leftEye, rightEye, nose, leftMouth, rightMouth)
        else -> null
    }
}

private fun IntelFacePoint.depthBelowEyeLine(firstEye: IntelFacePoint, eyeX: Double, eyeY: Double): Double =
    eyeX * (y - firstEye.y) - eyeY * (x - firstEye.x)

internal fun fitIntelFaceAlignment(
    observed: List<IntelFacePoint?>,
    frameWidth: Int,
    frameHeight: Int,
    yawDegrees: Float = 0f
): IntelFaceTransform? {
    if (frameWidth <= 0 || frameHeight <= 0 || observed.size != reference.size ||
        observed.any { it != null && !(it.x >= 0.0 && it.x < frameWidth && it.y >= 0.0 && it.y < frameHeight) } ||
        !hasExpectedLandmarkOrientation(observed, yawDegrees)
    ) return null

    var observedCount = 0
    var sourceXSum = 0.0
    var sourceYSum = 0.0
    var targetXSum = 0.0
    var targetYSum = 0.0
    for (index in observed.indices) {
        val point = observed[index] ?: continue
        observedCount++
        sourceXSum += point.x
        sourceYSum += point.y
        targetXSum += reference[index].x
        targetYSum += reference[index].y
    }
    val sourceCenterX = sourceXSum / observedCount
    val sourceCenterY = sourceYSum / observedCount
    val targetCenterX = targetXSum / observedCount
    val targetCenterY = targetYSum / observedCount
    var sourceEnergy = 0.0
    var dot = 0.0
    var cross = 0.0
    for (index in reference.indices) {
        val point = observed[index] ?: continue
        val x = point.x - sourceCenterX
        val y = point.y - sourceCenterY
        val targetX = reference[index].x - targetCenterX
        val targetY = reference[index].y - targetCenterY
        sourceEnergy += x * x + y * y
        dot += x * targetX + y * targetY
        cross += x * targetY - y * targetX
    }
    // The least-squares rotation and scale have the form [ real, -imaginary; imaginary, real ].
    val real = dot / sourceEnergy
    val imaginary = cross / sourceEnergy
    val transform = IntelFaceTransform(
        real, imaginary,
        targetCenterX - real * sourceCenterX + imaginary * sourceCenterY,
        targetCenterY - imaginary * sourceCenterX - real * sourceCenterY
    )
    if (!transform.canRenderCrop(frameWidth, frameHeight)) return null

    var squaredResidual = 0.0
    for (index in reference.indices) {
        val fitted = transform.map(observed[index] ?: continue)
        val x = fitted.x - reference[index].x
        val y = fitted.y - reference[index].y
        val squaredDistance = x * x + y * y
        if (squaredDistance > MAX_LANDMARK_RESIDUAL * MAX_LANDMARK_RESIDUAL) return null
        squaredResidual += squaredDistance
    }
    return transform.takeIf { squaredResidual / observedCount <= MAX_RMS_RESIDUAL * MAX_RMS_RESIDUAL }
}

private fun hasExpectedLandmarkOrientation(observed: List<IntelFacePoint?>, yawDegrees: Float): Boolean {
    val leftEye = observed[0] ?: return false
    val rightEye = observed[1] ?: return false
    val nose = observed[2] ?: return false
    val leftMouth = observed[3]
    val rightMouth = observed[4]
    val eyeX = rightEye.x - leftEye.x
    val eyeY = rightEye.y - leftEye.y
    if (eyeX * eyeX + eyeY * eyeY < 1.0) return false
    fun belowEyes(point: IntelFacePoint): Double = point.depthBelowEyeLine(leftEye, eyeX, eyeY)

    fun alongEyes(from: IntelFacePoint, to: IntelFacePoint): Double =
        eyeX * (to.x - from.x) + eyeY * (to.y - from.y)

    val noseDepth = belowEyes(nose)
    if (noseDepth <= 0.0 ||
        (leftMouth != null && belowEyes(leftMouth) <= noseDepth) ||
        (rightMouth != null && belowEyes(rightMouth) <= noseDepth)
    ) return false

    // At moderate yaw ML Kit can omit one mouth corner. Check its measured side
    // because the yaw sign can follow the detector's labeling convention.
    val moderateYaw = abs(yawDegrees) in 12f..36f
    return when {
        leftMouth != null && rightMouth != null -> alongEyes(leftMouth, rightMouth) > 0.0
        leftMouth != null -> moderateYaw && alongEyes(leftMouth, nose) > 0.0
        rightMouth != null -> moderateYaw && alongEyes(nose, rightMouth) > 0.0
        else -> false
    }
}
