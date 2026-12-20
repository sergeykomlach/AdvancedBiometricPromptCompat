package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import com.google.mlkit.vision.face.Face
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class FaceQualityRejection { SMALL, POSE, CROP, DARK, BLUR }

/** Owned by the inference worker. Read pixels once, preserving the aspect of a close face. */
internal class FaceQualityEvaluator {
    private val pixels = IntArray(FaceAntiSpoofing.INPUT_IMAGE_SIZE * FaceAntiSpoofing.INPUT_IMAGE_SIZE)

    /** The same preconditions apply before comparing PAD crops and before collecting real votes. */
    fun rejection(
        frame: FaceFrame,
        face: Face,
        config: EffectiveTensorFlowFaceConfig,
        checkSharpness: Boolean = true,
        stats: FaceQualityStats? = null
    ): FaceQualityRejection? {
        val box = face.boundingBox
        if (box.width() < config.minFaceSizePx || box.height() < config.minFaceSizePx) {
            return FaceQualityRejection.SMALL
        }
        if (!face.headEulerAngleX.isFinite() || !face.headEulerAngleY.isFinite() ||
            abs(face.headEulerAngleX) > config.maxHeadAngleX || abs(face.headEulerAngleY) > config.maxHeadAngleY
        ) return FaceQualityRejection.POSE

        val crop = createFaceLivenessCrop(frame.bitmap, box, config.livenessCropScale, face.headEulerAngleZ)
            ?: return FaceQualityRejection.CROP
        val score = try {
            sharpness(crop, config.minBrightnessLuma)
        } finally {
            crop.recycle()
        } ?: return FaceQualityRejection.DARK
        val blurry = checkSharpness && score < config.minLaplacianScore
        frame.detail?.let { stats?.add(it, maxOf(box.width(), box.height()), score, blurry) }
        return if (blurry) FaceQualityRejection.BLUR else null
    }

    /** A null score means the center of the face was too dark to evaluate. */
    fun sharpness(bitmap: Bitmap, minimumBrightness: Int): Int? {
        val width = bitmap.width
        val height = bitmap.height
        val size = width * height
        try {
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            for (i in 0 until size) {
                val pixel = pixels[i]
                val r = (pixel shr 16) and 0xff
                val g = (pixel shr 8) and 0xff
                val b = pixel and 0xff
                pixels[i] = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
            }
            var sum = 0
            var count = 0
            for (y in height / 4 until height * 3 / 4 step 4) {
                for (x in width / 4 until width * 3 / 4 step 4) {
                    sum += pixels[y * width + x]
                    count++
                }
            }
            if (count == 0 || sum / count < minimumBrightness) return null
            var score = 0
            for (y in 1 until height - 1) {
                for (x in 1 until width - 1) {
                    val i = y * width + x
                    val laplace = pixels[i - width] + pixels[i + width] + pixels[i - 1] +
                        pixels[i + 1] - 4 * pixels[i]
                    if (abs(laplace) > FaceAntiSpoofing.LAPLACE_THRESHOLD) score++
                }
            }
            return score
        } finally {
            pixels.fill(0, 0, size)
        }
    }
}

internal fun createFaceLivenessCrop(
    bitmap: Bitmap,
    faceBounds: Rect,
    cropScale: Float,
    rollDegrees: Float
): Bitmap? {
    if (!rollDegrees.isFinite()) return null
    val crop = faceLivenessCropBounds(faceBounds, bitmap.width, bitmap.height, cropScale)
        ?: return null
    val transform = if (rollDegrees == 0f || crop.width() != crop.height()) {
        null
    } else {
        faceLivenessRollTransform(crop, bitmap.width, bitmap.height, rollDegrees)
    }
    val scale = FaceAntiSpoofing.INPUT_IMAGE_SIZE.toFloat() / maxOf(crop.width(), crop.height())
    val width = (crop.width() * scale).roundToInt()
    val height = (crop.height() * scale).roundToInt()
    if (minOf(width, height) < 3) return null
    val output = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    return try {
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (transform != null) {
            canvas.drawBitmap(bitmap, transform, paint)
        } else {
            // Never introduce artificial edges or padding into the sharpness measurement.
            canvas.drawBitmap(bitmap, crop, Rect(0, 0, width, height), paint)
        }
        output
    } catch (error: Throwable) {
        output.recycle()
        throw error
    }
}

internal fun faceLivenessCropBounds(
    face: Rect,
    frameWidth: Int,
    frameHeight: Int,
    cropScale: Float
): Rect? {
    val minSide = maxOf(face.width(), face.height())
    if (face.width() < 2 || face.height() < 2 ||
        face.left < 0 || face.top < 0 || face.right > frameWidth || face.bottom > frameHeight ||
        !cropScale.isFinite() || cropScale < 1f
    ) return null

    // Keep the usual square unless the visible face itself exceeds the short frame edge.
    val side = (minSide * cropScale).roundToInt().coerceAtMost(minOf(frameWidth, frameHeight))
    val width = maxOf(side, face.width())
    val height = maxOf(side, face.height())
    val left = (face.exactCenterX() - width / 2f).roundToInt().coerceIn(0, frameWidth - width)
    val top = (face.exactCenterY() - height / 2f).roundToInt().coerceIn(0, frameHeight - height)
    return Rect(left, top, left + width, top + height)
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
    if (2.0 * radius > minOf(frameWidth, frameHeight)) return null
    // Move the rotated square inward just as the axis-aligned crop is moved at the frame edge.
    val x = crop.exactCenterX().toDouble().coerceIn(radius, frameWidth - radius).toFloat()
    val y = crop.exactCenterY().toDouble().coerceIn(radius, frameHeight - radius).toFloat()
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
