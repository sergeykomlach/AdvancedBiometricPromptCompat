package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.scale
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal const val MINI_FAS_NET_INPUT_SIZE = 80
internal const val MINI_FAS_NET_MAX_SPOOF_SCORE = 0.085f
internal const val MINI_FAS_NET_GPU_SCORE_TOLERANCE = 0.0001f
internal const val MINI_FAS_NET_CROP_SCALE = 2.7
private const val PROBABILITY_SUM_TOLERANCE = 0.001f

internal fun createMiniFasNetCrop(bitmap: Bitmap, face: Rect): Bitmap? {
    val bounds = miniFasNetCropBounds(face, bitmap.width, bitmap.height) ?: return null
    return createMiniFasNetInput(bitmap, bounds)
}

@JvmSynthetic
internal fun createMiniFasNetInput(bitmap: Bitmap, bounds: Rect): Bitmap? {
    if (bounds.isEmpty || bounds.left < 0 || bounds.top < 0 ||
        bounds.right > bitmap.width || bounds.bottom > bitmap.height
    ) return null
    val crop = Bitmap.createBitmap(bitmap, bounds.left, bounds.top, bounds.width(), bounds.height())
    return transformFaceCrop(bitmap, crop, Bitmap::recycle) {
        val scaled = it.scale(MINI_FAS_NET_INPUT_SIZE, MINI_FAS_NET_INPUT_SIZE, filter = true)
        if (scaled === bitmap) scaled.copy(scaled.config ?: Bitmap.Config.ARGB_8888, false)
        else scaled
    }
}

internal fun miniFasNetCropBounds(face: Rect, frameWidth: Int, frameHeight: Int): Rect? =
    miniFasNetCropBounds(face, frameWidth, frameHeight, MINI_FAS_NET_CROP_SCALE)

// The instrumentation comparison can narrow the same geometry without changing the manager's policy.
@JvmSynthetic
internal fun miniFasNetCropBounds(face: Rect, frameWidth: Int, frameHeight: Int, maxScale: Double): Rect? {
    if (maxScale !in 1.0..MINI_FAS_NET_CROP_SCALE) return null
    if (frameWidth < 2 || frameHeight < 2 || face.left < 0 || face.top < 0 ||
        face.right > frameWidth || face.bottom > frameHeight || face.isEmpty
    ) return null

    val width = face.width().toDouble()
    val height = face.height().toDouble()
    val scale = minOf(maxScale, miniFasNetCropScale(face, frameWidth, frameHeight))
    val horizontal = cropAxis(face.left, width, width * scale, frameWidth - 1)
    val vertical = cropAxis(face.top, height, height * scale, frameHeight - 1)
    // The source crop includes its last pixel. Android Rect uses exclusive right and bottom edges.
    return Rect(horizontal.first, vertical.first, horizontal.last + 1, vertical.last + 1)
}

internal fun miniFasNetCropScale(face: Rect, frameWidth: Int, frameHeight: Int): Double =
    minOf(MINI_FAS_NET_CROP_SCALE, (frameWidth - 1).toDouble() / face.width(), (frameHeight - 1).toDouble() / face.height())

/** Preserve the publisher's scaled rectangle when shifting it at an edge. */
private fun cropAxis(start: Int, size: Double, scaledSize: Double, lastPixel: Int): IntRange {
    val center = start + size / 2
    var first = center - scaledSize / 2
    var last = center + scaledSize / 2
    if (first < 0) {
        last -= first
        first = 0.0
    }
    if (last > lastPixel) {
        first -= last - lastPixel
        last = lastPixel.toDouble()
    }
    return first.toInt()..last.toInt()
}

internal fun writeMiniFasNetInput(pixels: IntArray, input: ByteBuffer) {
    input.rewind()
    input.order(ByteOrder.nativeOrder())
    // The converted model expects planar BGR with channel values in [0, 255].
    for (shift in 0..16 step 8) {
        for (pixel in pixels) {
            input.putFloat(((pixel ushr shift) and 0xFF).toFloat())
        }
    }
    input.rewind()
}

internal fun miniFasNetSpoofScore(probabilities: FloatArray): Float {
    if (probabilities.size != 3 || probabilities.any { !it.isFinite() || it !in 0f..1f } ||
        abs(probabilities.sum() - 1f) > PROBABILITY_SUM_TOLERANCE
    ) return Float.MAX_VALUE

    // Class 1 is live. A rounding difference must not reduce the combined spoof score.
    return maxOf(probabilities[0] + probabilities[2], 1f - probabilities[1]).coerceAtMost(1f)
}
