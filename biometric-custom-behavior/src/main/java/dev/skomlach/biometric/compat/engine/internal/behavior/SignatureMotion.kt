package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** Time-aligned motion for one signature. A pen lift consumes time but adds no displacement. */
internal class SignatureMotion private constructor(
    val durationMs: Double,
    private val steps: List<Velocity>
) {
    private class Velocity(val x: Double, val y: Double) {
        val speed = sqrt(x * x + y * y)
    }

    fun distanceTo(other: SignatureMotion) =
        BehaviorScorer.dynamicTimeWarpingDistance(steps, other.steps, WINDOW) { a, b ->
            val dx = a.x - b.x
            val dy = a.y - b.y
            sqrt(dx * dx + dy * dy) / (0.5 + a.speed + b.speed)
        }

    companion object {
        private const val STEPS = 48
        private const val WINDOW = 10

        fun from(points: List<BehaviorPoint>): SignatureMotion? {
            val start = points.firstOrNull()?.timestampMs ?: return null
            val duration = (points.last().timestampMs - start).toDouble()
            val span = max(points.maxOf { it.x } - points.minOf { it.x }, points.maxOf { it.y } - points.minOf { it.y })
            if (duration <= 0 || span <= 0f) return null
            // Uniform time intervals retain the local speed changes lost in arc-length resampling.
            var index = 1
            var x = points.first().x.toDouble()
            var y = points.first().y.toDouble()
            val steps = List(STEPS) { step ->
                val elapsed = (step + 1) * duration / STEPS
                while (index < points.lastIndex && points[index].timestampMs - start < elapsed) {
                    val before = points[index - 1]
                    val after = points[index]
                    if (after.strokeId != before.strokeId) {
                        // Rebase at pen-down without counting the air travel as ink velocity.
                        x += after.x.toDouble() - before.x
                        y += after.y.toDouble() - before.y
                    }
                    index++
                }
                val a = points[index - 1]
                val b = points[index]
                val ratio = if (a.strokeId == b.strokeId) {
                    (elapsed - (a.timestampMs - start)) / max(1L, b.timestampMs - a.timestampMs)
                } else 0.0
                val nextX = a.x + (b.x - a.x) * ratio
                val nextY = a.y + (b.y - a.y) * ratio
                val velocity = Velocity((nextX - x) * STEPS / span, (nextY - y) * STEPS / span)
                x = nextX
                y = nextY
                velocity
            }
            return SignatureMotion(duration, steps)
        }
    }
}

/** Only used to corroborate a near miss on a multi-stroke profile. */
internal object MultiStrokeSignatureMatcher {
    // Experimental limits from local MOBISIG and SignEEG comparisons.
    private const val MAX_COST = 0.25
    private const val MAX_SUPPORT_COST = 0.30
    private const val MIN_LIFT_MS = 40L
    private const val MAX_LOG_DURATION_DIFFERENCE = 0.16
    private const val MAX_RELATIVE_SIZE_DIFFERENCE = 0.05
    private const val MAX_LOCAL_STROKES = 16

    fun corroborates(
        references: List<BehaviorSample>,
        probe: BehaviorSample,
        shapes: List<Float>,
        source: BehaviorSource
    ): Boolean {
        val finger = when (source) {
            BehaviorSource.FINGER, BehaviorSource.KEYS_FINGER, BehaviorSource.TEXT_FINGER,
            BehaviorSource.HARDWARE_FINGER -> true
            BehaviorSource.STYLUS, BehaviorSource.KEYS_STYLUS, BehaviorSource.TEXT_STYLUS,
            BehaviorSource.HARDWARE_STYLUS -> false
            else -> return false
        }
        val target = contact(probe.strokePoints, finger) ?: return false
        if (target.longestPause < MIN_LIFT_MS) return false
        var support = 0
        var stylusSupport = 0
        val localCandidates = mutableListOf<BehaviorSample>()
        val costs = references.mapIndexed { i, sample ->
            val ref = contact(sample.strokePoints, finger) ?: return false
            val durationDifference = abs(ln(ref.motion.durationMs / target.motion.durationMs))
            // Count even small differences in the cost. Large relative changes cannot cast a vote.
            val sizeDifference = abs(ref.size - target.size)
            val compatibleSize = !finger || sizeDifference <= MAX_RELATIVE_SIZE_DIFFERENCE * max(ref.size, target.size)
            val velocity = ref.motion.distanceTo(target.motion)
            val pressure = abs(ref.pressure - target.pressure)
            val pause = abs(ref.pauseFraction - target.pauseFraction)
            val cost = (1.0 - shapes[i]) +
                0.40 * velocity +
                0.22 * durationDifference +
                0.30 * pressure +
                0.025 * abs(ref.lifts - target.lifts) +
                0.20 * pause + sizeDifference
            if (ref.lifts == target.lifts && ref.longestPause >= MIN_LIFT_MS &&
                durationDifference <= MAX_LOG_DURATION_DIFFERENCE &&
                compatibleSize
            ) {
                if (cost <= MAX_SUPPORT_COST) support++
                if (source == BehaviorSource.STYLUS && pressure <= 0.08 && pause <= 0.05) {
                    if (cost <= MAX_SUPPORT_COST && velocity <= 0.31) stylusSupport++
                    if (references.size == BehaviorMatcher.REQUIRED && target.lifts < MAX_LOCAL_STROKES &&
                        velocity <= 0.35 && cost <= 0.40
                    ) localCandidates += sample
                }
            }
            cost
        }.sorted()
        // Rank whole comparisons so different references cannot independently win each feature.
        val limit = if (references.size == BehaviorMatcher.REQUIRED && stylusSupport >= 2)
            MAX_SUPPORT_COST else MAX_COST
        if (support >= 2 && (3 * costs[0] + 2 * costs[1] + costs[2]) / 6 <= limit) return true
        if (localCandidates.size < 2) return false
        val targetStrokes = strokes(probe) ?: return false
        var votes = 0
        for (reference in localCandidates) {
            val enrolled = strokes(reference) ?: continue
            if (aligned(enrolled, targetStrokes)) votes++
            if (votes >= 2) return true
        }
        return false
    }

    private class Ink(val x: Float, val y: Float, val pressure: Float, val speed: Double)

    // Normalize once for the entire signature so moving or resizing a single stroke
    // stays visible. Only resample within a pen-down run, never across an air gap.
    private fun strokes(sample: BehaviorSample): List<List<Ink>>? {
        val points = BehaviorScorer.normalize(sample.strokePoints)
        if (points.isEmpty() || points.any { it.pressure == null || it.pressure !in 0f..1f }) return null
        val result = mutableListOf<List<Ink>>()
        var start = 0
        for (end in 1..points.size) {
            if (end < points.size && points[end].strokeId == points[start].strokeId) continue
            val path = BehaviorScorer.resampleByPathLength(points.subList(start, end), 16)
            if (path.isEmpty()) return null
            result += path.mapIndexed { i, point ->
                val pressure = point.pressure ?: return null
                val index = max(1, i)
                val b = path[index]
                val a = path[index - 1]
                val elapsed = b.timestampMs - a.timestampMs
                if (elapsed <= 0) return null
                val distance = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
                Ink(point.x, point.y, pressure, distance * 1_000_000.0 / elapsed)
            }
            start = end
        }
        return result
    }

    private fun aligned(enrolled: List<List<Ink>>, probe: List<List<Ink>>): Boolean {
        if (enrolled.size != probe.size || enrolled.size < 2) return false
        var sum = 0.0
        for (i in enrolled.indices) {
            val cost = BehaviorScorer.dynamicTimeWarpingDistance(enrolled[i], probe[i], window = 3) { a, b ->
                val x = (a.x - b.x).toDouble()
                val y = (a.y - b.y).toDouble()
                val speed = abs(a.speed - b.speed) / (0.5 + a.speed + b.speed)
                val pressure = abs(a.pressure - b.pressure)
                hypot(x, y) + 0.10 * speed + 0.25 * pressure
            }
            if (cost > 0.22) return false
            sum += cost
        }
        return sum / enrolled.size <= 0.12
    }

    private class Contact(
        val motion: SignatureMotion,
        val lifts: Int,
        val longestPause: Long,
        val pauseFraction: Double,
        val pressure: Double,
        val size: Double
    )

    private fun contact(points: List<BehaviorPoint>, finger: Boolean): Contact? {
        val motion = SignatureMotion.from(points) ?: return null
        var lifts = 0
        var longest = 0L
        var paused = 0L
        var pressure = 0.0
        var varies = false
        var size = 0.0
        var previous = points.first()
        for (point in points) {
            pressure += point.pressure ?: return null
            if (finger) {
                size += point.size ?: return null
                if (point.size != previous.size) varies = true
            } else if (point.pressure != previous.pressure) {
                varies = true
            }
            if (point.strokeId != previous.strokeId) {
                val gap = point.timestampMs - previous.timestampMs
                lifts++
                paused += gap
                longest = max(longest, gap)
            }
            previous = point
        }
        // A fixed device default cannot corroborate an otherwise insufficient shape.
        if (!varies || pressure <= 0.0) return null
        return Contact(motion, lifts, longest, paused / motion.durationMs, pressure / points.size, size / points.size)
    }
}
