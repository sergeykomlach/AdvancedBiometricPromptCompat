package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Local pen dynamics along the same arc-length axis as the shape matcher. Compare geometry,
 * speed, changes in speed and pressure on a single bounded alignment. Never bridge a lift.
 */
internal class SignatureDynamics(sample: BehaviorSample) {
    private class Step(val point: BehaviorPoint, val speed: Double?, val acceleration: Double?)

    private val duration = sample.strokePoints.run { (last().timestampMs - first().timestampMs).toDouble() }
    private val pressure = sample.strokePoints.run {
        all { it.pressure != null } && any { it.pressure != first().pressure }
    }
    private val steps: List<Step>

    init {
        val points = BehaviorScorer.normalize(BehaviorScorer.resampleByPathLength(sample.strokePoints))
        var previous: Double? = null
        steps = points.mapIndexed { i, point ->
            val a = points.getOrNull(i - 1)
            val speed = if (a == null || a.strokeId != point.strokeId) null else {
                val elapsed = (point.timestampMs - a.timestampMs).coerceAtLeast(1000L)
                ln(1.0 + separation(a, point) * 1_000_000 / elapsed)
            }
            val change = previous?.let { before -> speed?.minus(before) }
            previous = speed
            Step(point, speed, change)
        }
    }

    fun cost(other: SignatureDynamics): Double = align(other) { a, b ->
        if (pressure && other.pressure)
            0.20 * abs(a.pressure!!.toDouble() - b.pressure!!).coerceAtMost(1.0)
        else 0.0
    }

    private inline fun align(
        other: SignatureDynamics, contact: (BehaviorPoint, BehaviorPoint) -> Double
    ): Double {
        if (steps.isEmpty() || other.steps.isEmpty()) return Double.POSITIVE_INFINITY
        val timed = abs(ln(duration / other.duration))
        val path = BehaviorScorer.dynamicTimeWarpingDistance(steps, other.steps, 8) { a, b ->
            val geometry = separation(a.point, b.point)
            val speed = difference(a.speed, b.speed)
            val acceleration = difference(a.acceleration, b.acceleration)
            val clock = abs(a.point.timestampMs - b.point.timestampMs) / 1_000_000.0
            geometry + 0.10 * speed + 0.05 * acceleration + contact(a.point, b.point) + 0.25 * clock
        }
        return path + 0.09 * timed + 0.03 * abs(steps.last().point.strokeId - other.steps.last().point.strokeId)
    }

    /**
     * Preserve contact changes along the path independently of the screen's coordinate scale
     * and sensor gain. A missing, flat or effectively binary channel cannot corroborate ink.
     */
    internal fun fingerContact(sample: BehaviorSample): FingerContact? {
        val points = sample.strokePoints
        fun channel(read: (BehaviorPoint) -> Float?): ContactChannel? {
            val values = DoubleArray(points.size) { read(points[it])?.toDouble() ?: return null }
            val mean = values.average()
            if (steps.isEmpty() || !mean.isFinite() || mean <= 0.0 || values.distinct().size < 3 ||
                values.max() - values.min() < mean * 0.01) return null
            if ((1..points.lastIndex).none { i ->
                    points[i - 1].strokeId == points[i].strokeId && values[i - 1] != values[i]
                }) return null
            val deviation = sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
            return ContactChannel(mean, deviation / mean)
        }
        val force = channel(BehaviorPoint::pressure) ?: return null
        val area = channel(BehaviorPoint::size) ?: return null
        return FingerContact(this, force, area, SignatureMotion.from(sample.strokePoints) ?: return null)
    }

    internal class ContactChannel(val mean: Double, val variation: Double)

    internal class Stability(val motion: Double, val pressure: Double, val size: Double)

    internal class ContactCosts(val original: Double, val personal: Double)

    internal class FingerContact(
        private val trace: SignatureDynamics, private val pressure: ContactChannel,
        private val size: ContactChannel, private val motion: SignatureMotion
    ) {
        private fun differences(other: FingerContact) = doubleArrayOf(
            motion.distanceTo(other.motion),
            abs(ln(pressure.variation / other.pressure.variation)),
            abs(ln(size.variation / other.size.variation))
        )

        companion object {
            // Nine cross-visit comparisons per later triple, using trusted captures only.
            fun stability(first: List<FingerContact>, later: List<FingerContact>): Stability {
                val pairs = first.flatMap { a -> later.map { b -> a.differences(b) } }
                fun reliability(index: Int, scale: Double): Double {
                    val spread = pairs.map { it[index] }.sorted()[pairs.size / 2]
                    return 1.0 / (1.0 + (spread / scale).coerceAtMost(2.0))
                }
                val motion = reliability(0, 0.20)
                val pressure = reliability(1, 0.30)
                val size = reliability(2, 0.30)
                val average = (motion + pressure + size) / 3
                // Shrink halfway toward uniform weights. No channel can disappear.
                fun weight(value: Double) = 0.5 + 0.5 * value / average
                return Stability(weight(motion), weight(pressure), weight(size))
            }
        }

        fun distance(other: FingerContact): Double = costs(other, null).original

        fun costs(other: FingerContact, weights: Stability?): ContactCosts {
            val tempo = abs(ln(trace.duration / other.trace.duration))
            if (tempo > 0.25) return ContactCosts(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
            // Compare all channels at the same positions on one path. Independent DTWs
            // could move a pressure peak to a different stroke from the speed change.
            val joint = trace.align(other.trace) { a, b ->
                val force = abs(a.pressure!! / pressure.mean - b.pressure!! / other.pressure.mean)
                val area = abs(a.size!! / size.mean - b.size!! / other.size.mean)
                0.12 * force.coerceAtMost(1.0) + 0.12 * area.coerceAtMost(1.0)
            }
            // Resampling by path length can hide a hesitation or a change of direction.
            // Check the original time axis and the relative spread of each sensor as well.
            val base = joint + 0.08 * tempo
            val delta = differences(other)
            val rhythm = 0.25 * delta[0]
            val force = 0.08 * delta[1]
            val area = 0.12 * delta[2]
            val original = base + rhythm + force + area
            return ContactCosts(original, if (weights == null) original else
                base + rhythm * weights.motion + force * weights.pressure + area * weights.size)
        }
    }

    private fun separation(a: BehaviorPoint, b: BehaviorPoint) =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())

    private fun difference(a: Double?, b: Double?) = when {
        a == null && b == null -> 0.0
        a == null || b == null -> 1.0
        else -> abs(a - b).coerceAtMost(1.0)
    }
}
