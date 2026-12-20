package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln

/** Profile comparison only. Enrollment and single-template comparisons retain their shape metric. */
internal object BehaviorSignatureMatcher {
    const val MIN_SCORE = 0.905f
    private const val MIN_SHAPE = 0.80f
    private const val STRONG_MOTION_COST = 0.68

    fun score(references: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource): Float {
        val byReference = BehaviorScorer.signatureScores(references, probe)
        val similarities = byReference.sortedDescending()
        val shape = ((3.0 * similarities[0] + 2.0 * similarities[1] + similarities[2]) / 6.0).toFloat()
        if (shape < MIN_SHAPE) return shape

        if (references.any { !it.isContinuousStroke() }) {
            // A corroborated near miss may only reach the signature floor, also in COMBINED.
            if (shape >= MIN_SCORE) return shape
            val supported = MultiStrokeSignatureMatcher.corroborates(references, probe, byReference, source)
            return if (supported) MIN_SCORE else shape
        }
        if (!probe.isContinuousStroke()) return 0f
        val target = SignatureMotion.from(probe.strokePoints) ?: return 0f
        val motions = references.map { SignatureMotion.from(it.strokePoints) ?: return 0f }

        // Only the enrolled samples determine the allowed variation. The probe cannot widen it.
        var shapeSpread = 0.0
        var motionSpread = 0.0
        var pairs = 0
        for (i in 1 until references.size) {
            val previous = BehaviorScorer.signatureScores(references.subList(0, i), references[i])
            for (j in 0 until i) {
                shapeSpread += 1.0 - previous[j]
                motionSpread += motions[i].distanceTo(motions[j])
                pairs++
            }
        }
        val velocity = bestThree(motions.map { it.distanceTo(target) })
        val duration = bestThree(motions.map { abs(ln(it.durationMs / target.durationMs)) })
        // Development scales for projected single-stroke signatures, pending mobile validation.
        val cost = 0.30 * relative(1.0 - shape, shapeSpread / pairs, 0.14) +
            0.50 * relative(velocity, motionSpread / pairs, 0.28) +
            0.20 * duration / 0.16
        // A close shape must still have plausible motion. Recover a weaker shape only when
        // the motion cost clears the stricter limit measured on the development profiles.
        val confirmed = minOf(shape, motionScore(cost))
        return maxOf(confirmed, motionScore(cost / STRONG_MOTION_COST))
    }

    private fun motionScore(cost: Double) =
        (1.0 - cost * (1.0 - MIN_SCORE)).coerceIn(0.0, 1.0).toFloat()

    private fun BehaviorSample.isContinuousStroke() =
        strokePoints.isNotEmpty() && strokePoints.all { it.strokeId == strokePoints.first().strokeId }

    // Keep a nonzero scale for highly repeatable signatures and bound the influence of noisy ones.
    private fun relative(value: Double, spread: Double, scale: Double): Double =
        value / (0.2 * scale + 0.8 * minOf(spread, 1.45 * scale))

    private fun bestThree(distances: List<Double>): Double {
        val best = distances.sorted()
        return (3 * best[0] + 2 * best[1] + best[2]) / 6
    }
}
