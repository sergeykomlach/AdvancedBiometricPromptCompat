package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Independent of shape alignment. A traced outline can remain convincing while its
 * pen-down rhythm changes. Compare only with the original trusted captures from
 * the same surface. Additional signatures and verification probes never widen the limits.
 */
internal class SignatureImitationDetector(anchors: List<List<BehaviorPoint>>) {
    private val references = anchors.mapNotNull { motion(it) }
    val hasReferenceMotion: Boolean get() = references.size == BehaviorMatcher.REQUIRED

    init {
        require(anchors.size == BehaviorMatcher.REQUIRED)
    }

    fun assess(points: List<BehaviorPoint>): BehaviorRiskLevel {
        if (!hasReferenceMotion) return BehaviorRiskLevel.UNCERTAIN
        val probe = motion(points) ?: return BehaviorRiskLevel.UNCERTAIN
        // A single dissenting anchor prevents a low-risk signal. Require two strong
        // deviations for an alarm. Never assemble a vote from unrelated minima.
        val costs = references.map { it.distance(probe) }.sorted()
        return when {
            costs.last() <= 1.0 -> BehaviorRiskLevel.LOW
            costs[1] >= 2.0 -> BehaviorRiskLevel.ELEVATED
            else -> BehaviorRiskLevel.UNCERTAIN
        }
    }

    private class Motion(
        val duration: Double, val length: Double, val contact: Double, val distribution: DoubleArray,
        val rhythm: DoubleArray
    ) {
        val speed = length / contact

        fun distance(other: Motion): Double {
            // The global histogram cannot distinguish the same velocities in a different order.
            // Compare time fractions across consecutive eighths of the ink path, including lifts.
            val moved = rhythm.indices.sumOf { abs(rhythm[it] - other.rhythm[it]) } * 0.5
            var hellinger = 0.0
            for (i in distribution.indices) {
                val difference = distribution[i] - other.distribution[i]
                hellinger += difference * difference
            }
            return maxOf(
                abs(ln(duration / other.duration)) / 0.10,
                abs(ln(length / other.length)) / 0.14,
                abs(ln(speed / other.speed)) / 0.10,
                abs(contact / duration - other.contact / other.duration) / 0.06,
                moved / 0.08,
                0.5 * hellinger / 0.05
            )
        }
    }

    private companion object {
        const val ANGLES = 8
        const val SPEEDS = 5
        val octave = ln(2.0)

        // Called with a screened snapshot. Keep pauses, skip zero-time intervals and pen lifts.
        fun motion(points: List<BehaviorPoint>): Motion? {
            if (points.size < 2) return null
            val duration = (points.last().timestampMs - points.first().timestampMs).toDouble()
            var contact = 0.0
            var length = 0.0
            var timed = 0
            for (i in 1..points.lastIndex) {
                val a = points[i - 1]
                val b = points[i]
                if (a.strokeId != b.strokeId || b.timestampMs <= a.timestampMs) continue
                contact += (b.timestampMs - a.timestampMs).toDouble()
                length += hypot(b.x.toDouble() - a.x, b.y.toDouble() - a.y)
                timed++
            }
            if (timed < 12 || length <= 0.0 || contact <= 0.0 || contact > duration) return null
            val path = BehaviorScorer.resampleByPathLength(points, 9)
            if (path.size != 9) return null
            val rhythm = DoubleArray(8) { i ->
                (path[i + 1].timestampMs - path[i].timestampMs) / duration
            }
            // Soft bins of direction and log speed, weighted by elapsed contact time.
            // The last bin represents a stationary pen, whose direction is undefined.
            val bins = DoubleArray(ANGLES * SPEEDS + 1)
            for (i in 1..points.lastIndex) {
                val a = points[i - 1]
                val b = points[i]
                val dt = (b.timestampMs - a.timestampMs).toDouble()
                if (a.strokeId != b.strokeId || dt <= 0.0) continue
                val x = b.x.toDouble() - a.x
                val y = b.y.toDouble() - a.y
                val speed = hypot(x, y) / dt
                if (speed == 0.0) {
                    bins[bins.lastIndex] += dt
                    continue
                }
                val angle = (atan2(y, x) + PI) * ANGLES / (2 * PI)
                val band = (2.0 + ln(speed * contact / length) / octave).coerceIn(0.0, 4.0)
                val lo = band.toInt().coerceAtMost(SPEEDS - 2)
                val fraction = band - lo
                val left = angle.toInt()
                val right = angle - left
                for (k in 0..1) {
                    val offset = ((left + k) % ANGLES) * SPEEDS + lo
                    val mass = dt * if (k == 0) 1.0 - right else right
                    bins[offset] += mass * (1 - fraction)
                    bins[offset + 1] += mass * fraction
                }
            }
            for (i in bins.indices) bins[i] = sqrt(bins[i] / contact)
            return Motion(duration, length, contact, bins, rhythm)
        }
    }
}
