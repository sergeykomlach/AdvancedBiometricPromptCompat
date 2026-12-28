package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** Log times from three ten-key hardware references. Empirical bounds are documented in benchmark/PRACTICE.md. */
internal object HardwarePractice {
    const val SMALL_DRIFT = 0.10
    const val MAX_SPREAD = 0.70
    val slowInterval = ln(300.0)
    private val doubledSpeed = ln(2.0)
    private val moderateSpeedup = ln(1.5)

    /**
     * Return null for an unsupported acceleration in the dwell-dominant regime.
     * A separate cadence with clearly separated key presses can earn a smaller correction.
     */
    fun tempoLimit(
        references: List<List<Double>>, centers: List<Double>, probe: List<Double>, keys: Int
    ): Double? {
        val gaps = keys until probe.size
        val typical = mean(centers, gaps)
        if (typical <= slowInterval) return SMALL_DRIFT
        val speedup = typical - mean(probe, gaps)
        if (speedup <= 0.45) return SMALL_DRIFT

        val holds = 0 until keys
        val holdAgreement = agreement(references, holds) ?: return SMALL_DRIFT
        if (holdAgreement < 0.60) return SMALL_DRIFT
        val gapAgreement = agreement(references, gaps) ?: return SMALL_DRIFT
        if (holdAgreement < 0.70 || holdAgreement - gapAgreement < 0.20) {
            if (typical > ln(450.0) || speedup > doubledSpeed) return SMALL_DRIFT
            return if (separatedRhythm(references, centers, probe, holds, gaps)) moderateSpeedup
            else SMALL_DRIFT
        }

        // Changing pause positions are expected. An inconsistent amount of variation or
        // a long outlying pause makes a relative reduction in dispersion unreliable.
        val spreads = references.map { spread(it, gaps) }
        val widest = spreads.max()
        if (widest > MAX_SPREAD || widest - spreads.min() > 0.15) return SMALL_DRIFT

        val holdMatch = correlation(centers, probe, holds) ?: return null
        val gapMatch = correlation(centers, probe, gaps) ?: return null
        if (holdMatch < 0.75 || gapMatch <= 0.0 ||
            abs(mean(probe, holds) - mean(centers, holds)) > SMALL_DRIFT
        ) return null

        val rms = sqrt(spreads.sumOf { it * it } / spreads.size)
        return if (spread(probe, gaps) <= rms * 2 / 3) doubledSpeed else null
    }

    // Enrollment must distinguish even the shortest transition from the longest hold.
    // On the probe require a release before each next press and two similar timing patterns.
    private fun separatedRhythm(
        references: List<List<Double>>, centers: List<Double>, probe: List<Double>,
        holds: IntRange, gaps: IntRange
    ): Boolean {
        if (spread(centers, gaps) < 0.65) return false
        val longestHold = references.maxOf { row -> holds.maxOf { row[it] } }
        if (references.any { row -> gaps.any { row[it] <= longestHold } }) return false
        if (!stableHolds(references, holds)) return false

        val shorterBy = mean(centers, holds) - mean(probe, holds)
        if (shorterBy <= 0.0 || shorterBy > 0.20 || spread(probe, holds) < 0.20) return false
        // Each log ratio uses the hold of the key starting the interval. The final key has none.
        var separation = 0.0
        for (i in gaps) {
            val ratio = probe[i] - probe[i - gaps.first]
            if (ratio <= 0.0) return false
            separation += ratio
        }
        if (separation / gaps.count() < ln(3.0)) return false
        val holdMatch = correlation(centers, probe, holds) ?: return false
        val gapMatch = correlation(centers, probe, gaps) ?: return false
        if (holdMatch >= 0.80 && gapMatch >= 0.90) return true
        // Keep both correlation floors. A small mismatch can also be supported by
        // a close shape on positions that were reliable across all three references.
        if (holdMatch < 0.75 || gapMatch < 0.85) return false
        return RelativeRhythm(references, centers, holds).error(probe) <= 0.14 &&
            RelativeRhythm(references, centers, gaps).error(probe) <= 0.25
    }

    fun stableHolds(references: List<List<Double>>, holds: IntRange): Boolean {
        val means = references.map { mean(it, holds) }
        return means.max() - means.min() <= SMALL_DRIFT
    }

    fun agreement(references: List<List<Double>>, indices: IntRange): Double? {
        if (references.size < 2) return null
        var sum = 0.0
        var pairs = 0
        for (i in references.indices) {
            for (j in 0 until i) {
                sum += correlation(references[i], references[j], indices) ?: return null
                pairs++
            }
        }
        return sum / pairs
    }

    fun mean(values: List<Double>, indices: IntRange) = indices.sumOf { values[it] } / indices.count()

    fun spread(values: List<Double>, indices: IntRange, center: Double = mean(values, indices)): Double =
        sqrt(indices.sumOf {
            val delta = values[it] - center
            delta * delta
        } / indices.count())

    // A flat sequence has no defined Pearson correlation.
    fun correlation(a: List<Double>, b: List<Double>, indices: IntRange): Double? {
        val meanA = mean(a, indices)
        val meanB = mean(b, indices)
        var covariance = 0.0
        var energyA = 0.0
        var energyB = 0.0
        for (i in indices) {
            val x = a[i] - meanA
            val y = b[i] - meanB
            covariance += x * y
            energyA += x * x
            energyB += y * y
        }
        val norm = sqrt(energyA * energyB)
        return if (norm > 1e-12) covariance / norm else null
    }
}
