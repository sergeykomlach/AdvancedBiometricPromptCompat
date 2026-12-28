package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln

/** Profile comparison only. Enrollment and single-template comparisons retain their shape metric. */
internal object BehaviorSignatureMatcher {
    const val MIN_SCORE = 0.905f
    const val MOTION_SCALE = 0.28
    const val DURATION_SCALE = 0.16
    private const val MIN_SHAPE = 0.80f
    private const val STRONG_MOTION_COST = 0.68

    fun score(references: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource): Float {
        val byReference = BehaviorScorer.signatureScores(references, probe)
        val similarities = byReference.sortedDescending()
        val shape = ((3.0 * similarities[0] + 2.0 * similarities[1] + similarities[2]) / 6.0).toFloat()
        if (shape < MIN_SHAPE) return shape

        val multiStroke = references.any { !it.isContinuousStroke() }
        if (!multiStroke && !probe.isContinuousStroke()) return 0f
        var confirmed = shape
        if (!multiStroke || shape >= MIN_SCORE) {
            val cost = motionCost(references, probe, shape) ?: return 0f
            confirmed = minOf(shape, motionScore(cost))
            if (!multiStroke) return maxOf(confirmed, motionScore(cost / STRONG_MOTION_COST))
        }
        if (confirmed >= MIN_SCORE) return confirmed
        // Check contact on either side of the raw shape cutoff. It can only restore the floor.
        val supported = MultiStrokeSignatureMatcher.corroborates(references, probe, byReference, source)
        return if (supported) MIN_SCORE else confirmed
    }

    private fun motionCost(references: List<BehaviorSample>, probe: BehaviorSample, shape: Float): Double? {
        val target = SignatureMotion.from(probe.strokePoints) ?: return null
        val motions = references.map { SignatureMotion.from(it.strokePoints) ?: return null }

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
        // Arc-length normalization loses absolute tempo, including for very close shapes.
        return 0.30 * relative(1.0 - shape, shapeSpread / pairs, 0.14) +
            0.50 * relative(velocity, motionSpread / pairs, MOTION_SCALE) +
            0.20 * duration / DURATION_SCALE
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
