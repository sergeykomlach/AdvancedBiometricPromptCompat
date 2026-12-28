package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt

internal class WritingWindow(val style: DoubleArray, val directions: DoubleArray?) {
    var speeds: DoubleArray? = null
    var dynamics: FloatArray? = null

    fun features(): FloatArray? {
        val angles = directions ?: return null
        val motion = speeds ?: return null
        return FloatArray(angles.size + motion.size) { i ->
            (if (i < angles.size) angles[i] else motion[i - angles.size]).toFloat()
        }
    }

    fun styleDistance(other: WritingWindow) = handwritingDistance(style, other.style)

    fun motionCost(other: WritingWindow) =
        hypot(0.1 * styleDistance(other), PenTurns.distance(directions, other.directions))
}

/**
 * Distribution of consecutive pen directions roughly 20 ms apart. No positions,
 * stroke order or text survive a call. Missing timing evidence cannot cast a vote.
 */
internal class PenTurns(withSpeed: Boolean = false, temporal: Boolean = false) {
    private val bins = DoubleArray(SIDES * SIDES)
    private val speedBins = if (withSpeed) DoubleArray(SIDES * SPEEDS) else null
    private val dynamics = if (temporal) StrokeDynamics() else null
    private var observations = 0

    fun add(points: List<BehaviorPoint>) {
        dynamics?.add(points)
        var before = 0
        var after = 0
        for (i in points.indices) {
            val center = points[i]
            while (before < i && center.timestampMs - points[before + 1].timestampMs >= 20) before++
            after = maxOf(after, i)
            while (after < points.lastIndex && points[after].timestampMs - center.timestampMs < 20) after++
            val start = points[before]
            val end = points[after]
            if (start.strokeId != center.strokeId || end.strokeId != center.strokeId ||
                center.timestampMs - start.timestampMs !in 20L..30L ||
                end.timestampMs - center.timestampMs !in 20L..30L ||
                start.x == center.x && start.y == center.y ||
                center.x == end.x && center.y == end.y
            ) continue
            val incoming = direction(start, center)
            val outgoing = direction(center, end)
            val x = incoming.toInt()
            val y = outgoing.toInt()
            val fx = incoming - x
            val fy = outgoing - y
            val nextX = (x + 1) % SIDES
            val nextY = (y + 1) % SIDES
            bins[x * SIDES + y] += (1 - fx) * (1 - fy)
            bins[x * SIDES + nextY] += (1 - fx) * fy
            bins[nextX * SIDES + y] += fx * (1 - fy)
            bins[nextX * SIDES + nextY] += fx * fy
            speedBins?.let { histogram ->
                // Joint log speed / direction, measured over the same pen-down interval.
                val distance = hypot((center.x - start.x).toDouble(), (center.y - start.y).toDouble())
                val speed = distance / (center.timestampMs - start.timestampMs)
                val bin = (4.0 + 2.0 * ln(speed)).coerceIn(0.0, SPEEDS - 1.0)
                val lo = bin.toInt()
                val hi = minOf(lo + 1, SPEEDS - 1)
                val fraction = bin - lo
                histogram[x * SPEEDS + lo] += (1 - fx) * (1 - fraction)
                histogram[x * SPEEDS + hi] += (1 - fx) * fraction
                histogram[nextX * SPEEDS + lo] += fx * (1 - fraction)
                histogram[nextX * SPEEDS + hi] += fx * fraction
            }
            observations++
        }
    }

    private fun direction(a: BehaviorPoint, b: BehaviorPoint): Double {
        val angle = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
        return ((angle + PI) * SIDES / (2 * PI)) % SIDES
    }

    private fun histogram(values: DoubleArray) =
        if (observations >= 240) DoubleArray(values.size) { sqrt(values[it] / observations) } else null

    fun window(style: DoubleArray): WritingWindow {
        val speeds = speedBins?.let(::histogram)
        val phases = dynamics?.features()
        return WritingWindow(style, finish()).also {
            it.speeds = speeds
            it.dynamics = phases
        }
    }

    fun finish(): DoubleArray? {
        val result = histogram(bins)
        clear()
        return result
    }

    fun clear() {
        bins.fill(0.0)
        speedBins?.fill(0.0)
        dynamics?.clear()
        observations = 0
    }

    companion object {
        private const val SIDES = 12
        private const val SPEEDS = 8

        fun distance(a: DoubleArray?, b: DoubleArray?): Double {
            if (a == null || b == null) return Double.POSITIVE_INFINITY
            return sqrt(0.5 * a.indices.sumOf {
                val d = a[it] - b[it]
                d * d
            })
        }
    }
}

/**
 * Pool 12 phases of velocity and turning over whole pen-down strokes. Resampling
 * uses elapsed time within each stroke. Dividing displacement by mean displacement
 * cancels uniform changes of coordinate scale, DPI and writing speed. No trajectory,
 * absolute position, individual stroke or word order survives add().
 */
internal class StrokeDynamics {
    private val bins = DoubleArray(WriterEmbedding.TEMPORAL_INPUT_SIZE)
    private val counts = IntArray(12)

    fun add(points: List<BehaviorPoint>) {
        var start = 0
        for (i in 1..points.size) {
            if (i == points.size || points[i].strokeId != points[start].strokeId) {
                if (i - start >= 5) stroke(points, start, i - 1)
                start = i
            }
        }
    }

    private fun stroke(points: List<BehaviorPoint>, start: Int, end: Int) {
        val origin = points[start].timestampMs
        val duration = points[end].timestampMs - origin
        if (duration <= 0) return
        val steps = counts.size + 1
        val angles = DoubleArray(steps)
        val speeds = DoubleArray(steps)
        var x = points[start].x.toDouble()
        var y = points[start].y.toDouble()
        var right = start + 1
        for (i in 0 until steps) {
            val target = duration * (i + 1).toDouble() / steps
            while (right < end && points[right].timestampMs - origin < target) right++
            val a = points[right - 1]
            val b = points[right]
            val interval = b.timestampMs - a.timestampMs
            if (interval <= 0) return
            val fraction = (target - (a.timestampMs - origin)) / interval
            val nextX = a.x + fraction * (b.x - a.x)
            val nextY = a.y + fraction * (b.y - a.y)
            angles[i] = atan2(nextY - y, nextX - x)
            speeds[i] = hypot(nextX - x, nextY - y)
            x = nextX
            y = nextY
        }
        val mean = speeds.average()
        for (i in counts.indices) {
            if (speeds[i] == 0.0 || speeds[i + 1] == 0.0) continue
            val base = i * 24
            addBin(base, 12, (angles[i] + PI) * 6 / PI)
            addBin(base + 12, 6, (2.5 + 1.5 * ln(speeds[i] / mean)).coerceIn(0.0, 5.0))
            addBin(base + 18, 6, (angles[i + 1] - angles[i] + 2 * PI) * 3 / PI)
            counts[i]++
        }
    }

    private fun addBin(offset: Int, size: Int, bin: Double) {
        val index = bin.toInt()
        val weight = bin - index
        bins[offset + index % size] += 1 - weight
        bins[offset + (index + 1) % size] += weight
    }

    fun features(): FloatArray? = if (counts.any { it < 3 }) null else
        FloatArray(bins.size) { sqrt(bins[it] / counts[it / 24]).toFloat() }

    companion object {
        // Mean squared Hellinger distance between phase histograms. Skip absolute
        // directions and retain the two distributions of relative speed and turning.
        fun motionDistanceSquared(a: FloatArray, b: FloatArray): Double {
            var distance = 0.0
            for (phase in 0 until 12) for (bin in 12 until 24) {
                val i = phase * 24 + bin
                val delta = a[i].toDouble() - b[i]
                distance += delta * delta
            }
            return distance / (2 * 2 * 12)
        }
    }

    fun clear() {
        counts.fill(0)
        bins.fill(0.0)
    }
}

/**
 * Experimental stylus encoder for one background worker. Supply a trusted model of the
 * specified shape. One output unit is the calibrated distance limit. The callback must
 * return a fresh array and must not retain the transient input or re-enter the session.
 * Only for supplemental continuous evidence, never for authorization or model-bound scores.
 */
class WriterEmbedding private constructor(
    internal val temporal: Boolean,
    private val encode: (FloatArray) -> FloatArray
) {
    constructor(encode: (FloatArray) -> FloatArray) : this(false, encode)

    companion object {
        const val INPUT_SIZE = 240
        const val TEMPORAL_INPUT_SIZE = 288
        const val OUTPUT_SIZE = 64

        /** Shadow only. Expects the 12 × 24 normalized stroke-phase model, not the turn histogram model. */
        fun temporal(encode: (FloatArray) -> FloatArray): WriterEmbedding = WriterEmbedding(true, encode)
    }

    internal fun project(window: WritingWindow): FloatArray? {
        val input = (if (temporal) window.dynamics?.copyOf() else window.features()) ?: return null
        return try {
            val size = if (temporal) TEMPORAL_INPUT_SIZE else INPUT_SIZE
            if (input.size != size || !input.all { it.isFinite() }) return null
            val vector = encode(input)
            if (vector.size != OUTPUT_SIZE || !vector.all { it.isFinite() }) return null
            vector.copyOf()
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        } finally {
            input.fill(0f)
        }
    }
}

/** The second window must independently support the same rule as the first one. */
internal class ContinuousEvidence(
    private val references: List<WritingWindow>,
    private val model: WriterEmbedding? = null
) {
    private var confirmingStyle = false
    private var confirmingTurns = false
    private var confirmingWriter = false
    private var center: DoubleArray? = null
    var proposedRecovery = false
        private set

    fun prepare(): Boolean {
        val encoder = model ?: return true
        val vectors = references.map { encoder.project(it) ?: return false }
        if (vectors.all { it.contentEquals(vectors.first()) }) return false
        center = DoubleArray(WriterEmbedding.OUTPUT_SIZE) { i -> vectors.sumOf { it[i].toDouble() } / vectors.size }
        return true
    }

    // With three windows, two close pairs cover every reference. Check the third
    // distance too, so a chain of near neighbours cannot hide a distant outlier.
    fun repeatableStyle(): Boolean {
        val pairs = references.indices.flatMap { i ->
            (0 until i).map { j -> references[i].styleDistance(references[j]) }
        }
        return supportedStyle(pairs.sorted())
    }

    private fun supportedStyle(sorted: List<Double>) = sorted[1] <= 0.55 && sorted.last() <= 1.0

    fun observe(probe: WritingWindow): HandwritingSignal {
        proposedRecovery = false
        val costs = references.map { it.styleDistance(probe) }.sorted()
        val strong = costs.last() <= 0.55
        val supported = supportedStyle(costs)
        val motion = if (probe.directions == null) Double.POSITIVE_INFINITY
            else references.map { it.motionCost(probe) }.sorted()[1]
        val aligned = motion <= 0.14
        val confirming = confirmingStyle || confirmingTurns
        val average = center
        // An extra window requested only by the model is not a free retry of the original rule.
        if ((!confirmingWriter || confirming) &&
            (strong || confirmingStyle && supported || confirmingTurns && aligned)
        ) return finish(true)
        if (confirming && !confirmingWriter) return finish(false)
        // Averaging probes can cancel opposite errors. Each window must independently
        // match the same frozen center. At least one must also have original support.
        val matchesWriter = if (model != null && average != null && costs[1] <= 1.25 && motion <= 0.25) {
            val vector = model.project(probe) ?: return HandwritingSignal.UNAVAILABLE
            val squared = vector.indices.sumOf { i ->
                val delta = vector[i].toDouble() - average[i]
                delta * delta
            }
            vector.fill(0f)
            squared <= 1.0
        } else false
        if (confirmingWriter) {
            // Shadow only. The paired study found additional false matches on unseen hardware.
            proposedRecovery = matchesWriter && (confirming || supported || aligned)
            return finish(false)
        }
        if (!supported && !aligned && !matchesWriter) return HandwritingSignal.RECHECK
        confirmingStyle = supported
        confirmingTurns = aligned
        confirmingWriter = matchesWriter
        return HandwritingSignal.COLLECTING
    }

    private fun finish(accepted: Boolean): HandwritingSignal {
        confirmingStyle = false
        confirmingTurns = false
        confirmingWriter = false
        return if (accepted) HandwritingSignal.CONSISTENT else HandwritingSignal.RECHECK
    }

    fun clear() {
        finish(false)
        proposedRecovery = false
        center?.fill(0.0)
        center = null
    }
}
