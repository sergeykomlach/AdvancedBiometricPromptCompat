package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.scale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun createFaceLivenessCrop(
    bitmap: Bitmap,
    faceBounds: Rect,
    cropScale: Float,
    rollDegrees: Float
): Bitmap? {
    val crop = faceLivenessCropBounds(faceBounds, bitmap.width, bitmap.height, cropScale)
        ?: return null
    val inputSize = FaceAntiSpoofing.INPUT_IMAGE_SIZE
    if (rollDegrees != 0f) {
        val transform = faceLivenessRollTransform(crop, bitmap.width, bitmap.height, rollDegrees)
            ?: return null
        val output = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(output).drawBitmap(bitmap, transform, Paint(Paint.FILTER_BITMAP_FLAG))
            output
        } catch (error: Throwable) {
            output.recycle()
            throw error
        }
    }

    val source = Bitmap.createBitmap(bitmap, crop.left, crop.top, crop.width(), crop.height())
    return transformFaceCrop(bitmap, source, Bitmap::recycle) {
        val scaled = it.scale(inputSize, inputSize, filter = true)
        // The returned crop belongs to the inference worker.
        if (scaled === bitmap) scaled.copy(scaled.config ?: Bitmap.Config.ARGB_8888, false)
        else scaled
    }
}

internal fun faceLivenessCropBounds(
    face: Rect,
    frameWidth: Int,
    frameHeight: Int,
    cropScale: Float
): Rect? {
    val minSide = maxOf(face.width(), face.height())
    val frameSide = minOf(frameWidth, frameHeight)
    if (face.width() < 2 || face.height() < 2 || minSide > frameSide ||
        face.left < 0 || face.top < 0 || face.right > frameWidth || face.bottom > frameHeight ||
        !cropScale.isFinite() || cropScale < 1f
    ) return null

    // Keep the quality check square at frame edges so resizing preserves its shape.
    val side = (minSide * cropScale).coerceAtMost(frameSide.toFloat()).roundToInt()
    val left = (face.exactCenterX() - side / 2f).roundToInt().coerceIn(0, frameWidth - side)
    val top = (face.exactCenterY() - side / 2f).roundToInt().coerceIn(0, frameHeight - side)
    return Rect(left, top, left + side, top + side)
}

internal fun faceLivenessRollTransform(
    crop: Rect,
    frameWidth: Int,
    frameHeight: Int,
    rollDegrees: Float
): Matrix? {
    if (!rollDegrees.isFinite()) return null
    val angle = Math.toRadians(rollDegrees.toDouble())
    val radius = crop.width() / 2.0 * (abs(cos(angle)) + abs(sin(angle)))
    val x = crop.exactCenterX()
    val y = crop.exactCenterY()
    // Keep padded corners out of the brightness and sharpness checks.
    if (x - radius < 0 || x + radius > frameWidth || y - radius < 0 || y + radius > frameHeight) {
        return null
    }
    val size = FaceAntiSpoofing.INPUT_IMAGE_SIZE
    val scale = size.toFloat() / crop.width()
    return Matrix().apply {
        setTranslate(-x, -y)
        // ML Kit reports positive roll counterclockwise. Bitmap coordinates rotate clockwise.
        postRotate(rollDegrees)
        postScale(scale, scale)
        postTranslate(size / 2f, size / 2f)
    }
}
