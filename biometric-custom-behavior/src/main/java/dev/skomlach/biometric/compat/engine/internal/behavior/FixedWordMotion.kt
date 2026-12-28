package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln

/** Each stroke has its own clock. Lifts contribute elapsed time but never pen velocity. */
internal class FixedWordMotion private constructor(
    private val strokes: List<SignatureMotion>,
    private val pauses: List<Long>,
    private val style: DoubleArray
) {
    class Cost(val base: Double, val velocity: Double, val pause: Double) {
        val total get() = base + velocity + pause
        // Frozen on the original 30 PluColl prompts. Both limits apply to the same reference.
        fun supports() = base + velocity <= 0.21 && total <= 0.24
    }

    fun compare(other: FixedWordMotion, shape: Float): Cost? = compare(other, shape, null)

    fun compare(other: FixedWordMotion, shape: Float, weights: DoubleArray?): Cost? {
        if (strokes.size != other.strokes.size || shape < 0.75f) return null
        if (weights != null && weights.size != strokes.size) return null
        var duration = 0.0
        var motion = 0.0
        for ((i, stroke) in strokes.withIndex()) {
            val target = other.strokes[i]
            val weight = weights?.get(i) ?: 1.0
            duration += weight * abs(ln(stroke.durationMs / target.durationMs))
            motion += weight * stroke.distanceTo(target)
        }
        val gap = if (pauses.isEmpty()) 0.0 else pauses.indices.sumOf { i ->
            abs(ln((pauses[i] + 20.0) / (other.pauses[i] + 20.0)))
        } / pauses.size
        val base = (1.0 - shape) + 0.06 * handwritingDistance(style, other.style) +
            0.15 * duration / strokes.size
        return Cost(base, 0.45 * motion / strokes.size, 0.12 * gap)
    }

    companion object {
        /** Fixed before verification. Keep every stroke, including the least repeatable one. */
        fun stability(references: List<FixedWordMotion?>): DoubleArray? {
            if (references.size != BehaviorMatcher.REQUIRED) return null
            val runs = references.map { it?.strokes ?: return null }
            val count = runs.first().size
            if (runs.any { it.size != count }) return null
            val weights = DoubleArray(count) { i ->
                var spread = 0.0
                var pairs = 0
                for (a in runs.indices) for (b in 0 until a) {
                    val first = runs[a][i]
                    val second = runs[b][i]
                    spread += first.distanceTo(second) + abs(ln(first.durationMs / second.durationMs)) / 3
                    pairs++
                }
                1.0 / (0.20 + spread / pairs).coerceAtMost(0.60)
            }
            val mean = weights.average()
            for (i in weights.indices) weights[i] /= mean
            return weights
        }

        fun from(sample: BehaviorSample): FixedWordMotion? {
            val points = sample.strokePoints
            val strokes = mutableListOf<SignatureMotion>()
            val pauses = mutableListOf<Long>()
            var start = 0
            for (end in 1..points.size) {
                if (end < points.size && points[end].timestampMs <= points[end - 1].timestampMs) return null
                if (end < points.size && points[end].strokeId == points[start].strokeId) continue
                if (strokes.size >= 16) return null
                strokes += SignatureMotion.from(points.subList(start, end)) ?: return null
                if (end < points.size) {
                    pauses += points[end].timestampMs - points[end - 1].timestampMs
                }
                start = end
            }
            if (strokes.size < 2) return null
            return FixedWordMotion(strokes, pauses, WordWindow().apply { add(sample) }.finish())
        }
    }
}
