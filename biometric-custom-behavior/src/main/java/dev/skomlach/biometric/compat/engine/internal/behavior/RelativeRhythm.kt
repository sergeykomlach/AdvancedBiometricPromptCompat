package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs

/**
 * One channel of log timings. A uniform change of pace translates every position
 * by the same amount. Removing that offset leaves the shape of the sequence.
 * Learn the reliability of each position only from the enrollment attempts.
 */
internal class RelativeRhythm(
    references: List<List<Double>>,
    centers: List<Double>,
    private val positions: IntRange
) {
    val level = HardwarePractice.mean(centers, positions)
    private val shape = DoubleArray(positions.count()) { centers[positions.first + it] - level }
    private val weights: DoubleArray
    private val total: Double

    init {
        val means = references.map { HardwarePractice.mean(it, positions) }
        weights = DoubleArray(shape.size) { index ->
            val position = positions.first + index
            var low = Double.POSITIVE_INFINITY
            var high = Double.NEGATIVE_INFINITY
            for (i in references.indices) {
                val residual = references[i][position] - means[i]
                low = minOf(low, residual)
                high = maxOf(high, residual)
            }
            // A position never gets infinite weight, even for identical reference timings.
            1.0 / (0.12 + (high - low))
        }
        total = weights.sum()
    }

    fun error(probe: List<Double>): Double {
        val mean = HardwarePractice.mean(probe, positions)
        var sum = 0.0
        for (i in shape.indices) {
            sum += weights[i] * abs(probe[positions.first + i] - mean - shape[i])
        }
        return sum / total
    }
}
