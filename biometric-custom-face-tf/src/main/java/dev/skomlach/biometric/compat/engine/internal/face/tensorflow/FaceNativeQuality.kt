package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Rect
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.nativeFaceBounds
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Diagnostic values in Y-plane units. These measurements never authorize a face. */
internal data class FaceNativeQuality(
    val brightness: Int, // Mean luma
    val contrast: Int, // Luma standard deviation
    val laplacian: Int, // RMS four-neighbor Laplacian
    val tenengrad: Int, // RMS Sobel gradient divided by the step response (4)
    val noise: Int // RMS mixed second differences divided by the kernel norm (6)
)

/** Debug-only averages, split by the existing quality decision. Retains neither frames nor landmarks. */
internal class FaceQualityStats {
    private val accepted = LongArray(8)
    private val blurred = LongArray(8)

    fun add(value: FaceNativeQuality, size: Int, score: Int, blurry: Boolean) {
        val data = if (blurry) blurred else accepted
        data[0]++
        data[1] += size.toLong()
        data[2] += score.toLong()
        data[3] += value.brightness.toLong()
        data[4] += value.contrast.toLong()
        data[5] += value.laplacian.toLong()
        data[6] += value.tenengrad.toLong()
        data[7] += value.noise.toLong()
    }

    fun finish(): String? {
        fun averages(data: LongArray): String {
            if (data[0] == 0L) return "none"
            val summary = "n=${data[0]} " + (1..data.lastIndex).map { data[it] / data[0] }
            data.fill(0)
            return summary
        }
        if (accepted[0] + blurred[0] == 0L) return null
        return "FaceTF means [facePx,score,Y,contrast,laplacian,tenengrad,noise] " +
            "clear=${averages(accepted)} blur=${averages(blurred)}"
    }
}

/** Sample up to 64×64 native 3×3 neighborhoods inside the face before rotation or resampling. */
internal fun measureFaceDetail(
    y: ByteArray, rowStride: Int, width: Int, height: Int, rotation: Int, face: Rect
): FaceNativeQuality? {
    if (width < 3 || height < 3 || rowStride < width ||
        (height - 1L) * rowStride + width > y.size
    ) return null
    val box = nativeFaceBounds(face, width, height, rotation) ?: return null
    val columns = minOf(64, box.width() - 2)
    val rows = minOf(64, box.height() - 2)
    if (columns <= 0 || rows <= 0) return null

    var sum = 0
    var squares = 0
    var laplacian = 0L
    var gradients = 0L
    var residuals = 0L
    for (row in 0 until rows) {
        val top = box.top + ((2L * row + 1) * (box.height() - 2) / (2 * rows)).toInt()
        for (column in 0 until columns) {
            val left = box.left + ((2L * column + 1) * (box.width() - 2) / (2 * columns)).toInt()
            val i = (top + 1) * rowStride + left + 1
            val a = y[i - rowStride - 1].toInt() and 255
            val b = y[i - rowStride].toInt() and 255
            val c = y[i - rowStride + 1].toInt() and 255
            val d = y[i - 1].toInt() and 255
            val center = y[i].toInt() and 255
            val f = y[i + 1].toInt() and 255
            val g = y[i + rowStride - 1].toInt() and 255
            val h = y[i + rowStride].toInt() and 255
            val j = y[i + rowStride + 1].toInt() and 255
            val neighbors = b + d + f + h
            val delta = neighbors - 4 * center
            val dx = c + 2 * f + j - a - 2 * d - g
            val dy = g + 2 * h + j - a - 2 * b - c
            // Suppress horizontal and vertical edges to distinguish noise from coherent detail.
            val residual = a + c + g + j - 2 * neighbors + 4 * center
            sum += center
            squares += center * center
            laplacian += delta * delta
            gradients += dx * dx + dy * dy
            residuals += residual * residual
        }
    }
    val count = (columns * rows).toDouble()
    val mean = sum / count
    return FaceNativeQuality(
        mean.roundToInt(),
        sqrt((squares / count - mean * mean).coerceAtLeast(0.0)).roundToInt(),
        sqrt(laplacian / count).roundToInt(),
        (sqrt(gradients / count) / 4).roundToInt(),
        (sqrt(residuals / count) / 6).roundToInt()
    )
}
