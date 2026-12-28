package dev.skomlach.biometric.compat.engine.internal.behavior

import android.view.MotionEvent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Additional axes for one measured point, in radians. Tilt is zero at the surface normal. */
class StylusPoint(val point: BehaviorPoint, val tiltRadians: Float, val azimuthRadians: Float) {
    companion object {
        /**
         * Read an already validated single-pointer stylus DOWN or MOVE, including history.
         * The caller still owns provenance, device binding, order, cancellation and consent.
         * Null signals an unsupported or invalid batch. Never substitute zero for a missing axis.
         */
        @JvmStatic
        fun fromEvent(event: MotionEvent, strokeId: Int): List<StylusPoint>? {
            if (strokeId < 0 || event.pointerCount != 1 || event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS ||
                event.actionMasked != MotionEvent.ACTION_DOWN && event.actionMasked != MotionEvent.ACTION_MOVE ||
                event.actionMasked == MotionEvent.ACTION_DOWN && event.historySize != 0 ||
                event.historySize >= BehaviorSample.MAX_SIGNATURE_POINTS) return null
            val device = event.device ?: return null
            for (axis in intArrayOf(MotionEvent.AXIS_TILT, MotionEvent.AXIS_ORIENTATION, MotionEvent.AXIS_PRESSURE)) {
                val range = device.getMotionRange(axis, event.source) ?: return null
                if (!range.range.isFinite() || range.range <= 0f) return null
            }
            return List(event.historySize + 1) { i ->
                val current = i == event.historySize
                fun value(axis: Int) = if (current) event.getAxisValue(axis)
                    else event.getHistoricalAxisValue(axis, i)
                val point = BehaviorPoint(value(MotionEvent.AXIS_X), value(MotionEvent.AXIS_Y),
                    if (current) event.eventTime else event.getHistoricalEventTime(i),
                    value(MotionEvent.AXIS_PRESSURE), value(MotionEvent.AXIS_SIZE), strokeId)
                StylusPoint(point, value(MotionEvent.AXIS_TILT), value(MotionEvent.AXIS_ORIENTATION))
                    .takeIf { it.validAxes() } ?: return null
            }
        }
    }

    internal fun validAxes() = tiltRadians in 0f..(PI / 2).toFloat() &&
        azimuthRadians in -PI.toFloat()..PI.toFloat() &&
        point.pressure?.let { it.isFinite() && it >= 0f } == true
}

/**
 * Optional same-device stylus diagnostic. Supply three independent trusted signatures.
 * Run off the UI thread, in order. Close on interruption or a change of device, display
 * rotation, owner or consent. No sensor observation can upgrade the ordinary verdict.
 */
class StylusSignatureProfile private constructor(
    private val challenge: BehaviorChallenge, private val references: MutableList<List<Reading>>
) : AutoCloseable {
    private var busy = false
    var sensorRisk: BehaviorRiskLevel? = null
        @Synchronized get
        private set
    var recoverySuggested: Boolean = false
        @Synchronized get
        private set

    companion object {
        @JvmStatic
        fun enroll(samples: List<List<StylusPoint>>): StylusSignatureProfile? =
            enroll(samples, BehaviorModels.registry)

        @JvmSynthetic
        internal fun enroll(
            samples: List<List<StylusPoint>>, models: BehaviorModelRegistry
        ): StylusSignatureProfile? {
            if (samples.size != BehaviorMatcher.REQUIRED) return null
            val captures = samples.map { snapshot(it) ?: return null }
            val base = BehaviorChallenge.enrollSignature(HandwritingTool.STYLUS,
                captures.map { it.map(StylusPoint::point) }, models) ?: return null
            return StylusSignatureProfile(base, captures.mapTo(mutableListOf(), ::readings))
        }

        private fun snapshot(input: List<StylusPoint>): List<StylusPoint>? {
            if (input.size !in 2..BehaviorSample.MAX_SIGNATURE_POINTS) return null
            val copy = input.toList()
            if (copy.size !in 2..BehaviorSample.MAX_SIGNATURE_POINTS || copy.any { !it.validAxes() } ||
                copy.all { it.point.pressure == copy.first().point.pressure }) return null
            return copy
        }

        // Equal acquisition quantiles cap alignment work even on high-rate tablets.
        private fun readings(input: List<StylusPoint>): List<Reading> {
            val count = minOf(input.size, 32)
            return List(count) { i -> Reading(input[i * input.lastIndex / (count - 1)]) }
        }

        private fun sample(capture: List<StylusPoint>) = BehaviorSample(
            BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), capture.map(StylusPoint::point)
        )

        internal fun suggests(dynamic: Boolean, motion: BehaviorRiskLevel?, sensor: BehaviorRiskLevel?) =
            dynamic && motion != null && motion != BehaviorRiskLevel.ELEVATED && sensor == BehaviorRiskLevel.LOW
    }

    /** Unit vectors avoid the azimuth discontinuity and suppress the bearing of a vertical pen. */
    private class Reading(point: StylusPoint) {
        private val pressure = requireNotNull(point.point.pressure).toDouble()
        private val x = sin(point.tiltRadians.toDouble()) * cos(point.azimuthRadians.toDouble())
        private val y = sin(point.tiltRadians.toDouble()) * sin(point.azimuthRadians.toDouble())
        private val z = cos(point.tiltRadians.toDouble())

        fun cost(other: Reading): Double {
            val dx = x - other.x
            val dy = y - other.y
            val dz = z - other.z
            val dp = pressure - other.pressure
            return sqrt(dx * dx + dy * dy + dz * dz + dp * dp)
        }
    }

    private fun risk(capture: List<StylusPoint>): BehaviorRiskLevel {
        val probe = readings(capture)
        val cost = references.map { anchor ->
            val band = maxOf(5, abs(anchor.size - probe.size))
            BehaviorScorer.dynamicTimeWarpingDistance(anchor, probe, band, Reading::cost)
        }.sorted()[1]
        return when {
            cost < 0.12 -> BehaviorRiskLevel.LOW
            cost >= 0.24 -> BehaviorRiskLevel.ELEVATED
            else -> BehaviorRiskLevel.UNCERTAIN
        }
    }

    /** Missing axes, replay and unavailable input terminate the enhanced session. */
    fun observe(points: List<StylusPoint>): BehaviorVerdict? {
        val capture = synchronized(this) {
            if (busy || references.isEmpty()) return unavailable()
            sensorRisk = null
            recoverySuggested = false
            busy = true
            snapshot(points) ?: return unavailable()
        }
        // A host classifier can block or revoke consent. Never hold our lock across it.
        val verdict = challenge.observe(sample(capture), BehaviorChannel.STYLUS)
        return synchronized(this) {
            busy = false
            if (verdict == null || references.isEmpty()) return unavailable()
            val motion = challenge.imitationRisk
            if (motion != null) {
                sensorRisk = risk(capture)
                recoverySuggested = suggests(challenge.recoverySuggested, motion, sensorRisk)
            }
            verdict
        }
    }

    private fun unavailable(): BehaviorVerdict? {
        close()
        return null
    }

    @Synchronized
    override fun close() {
        references.clear()
        challenge.close()
        sensorRisk = null
        recoverySuggested = false
    }
}
