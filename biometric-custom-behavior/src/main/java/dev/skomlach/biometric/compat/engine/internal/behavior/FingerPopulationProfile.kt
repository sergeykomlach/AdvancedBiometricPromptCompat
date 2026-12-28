package dev.skomlach.biometric.compat.engine.internal.behavior

import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Distance from a population summary. Rarity does not establish identity or resistance to imitation. */
enum class FingerPopulationFit { INSUFFICIENT_DATA, TYPICAL, BORDERLINE, UNCOMMON }

/**
 * Immutable, advisory statistics for one finger input task and capture setup. No per-writer
 * vectors or paths survive calibration. Use on a worker thread with trusted enrollment only.
 * The host owns consent, input lifetime, matching the prompt/device and excluding the owner
 * from calibration. Do not grant access, relax a model veto or impose lockout using this result.
 */
class FingerPopulationProfile private constructor(
    val mode: HandwritingMode,
    val writerCount: Int,
    private val center: IntArray,
    private val spread: IntArray
) {
    /** Three fresh repeated marks or 36 segmented words, matching the calibration mode. */
    fun assess(mode: HandwritingMode, samples: List<List<BehaviorPoint>>): FingerPopulationFit =
        assess(mode, samples, BehaviorModels.registry)

    @JvmSynthetic
    internal fun assess(
        mode: HandwritingMode, samples: List<List<BehaviorPoint>>, models: BehaviorModelRegistry
    ): FingerPopulationFit {
        val missing = FingerPopulationFit.INSUFFICIENT_DATA
        if (mode != this.mode) return missing
        val refs = FingerWritingBatch(0, samples).screen(mode.enrollmentWords, mutableSetOf()) ?: return missing
        val points = refs.map { it.strokePoints }
        val suitability = when (mode) {
            HandwritingMode.HANDWRITING ->
                BehaviorChallenge.enrollFingerWriting(Any(), points, models)?.use { it.fingerSuitability }
            HandwritingMode.CONTINUOUS_HANDWRITING ->
                mode.enrollWithFingerStyle(points, HandwritingTool.FINGER)?.use { it.fingerSuitability }
        }
        if (suitability == null || suitability == FingerProfileSuitability.INSUFFICIENT_DATA) return missing
        // Every window must be unusual. Cap a single axis so a sensor outlier cannot suffice.
        val windows = features(mode, refs) ?: return missing
        val distance = windows.minOf { window ->
            sqrt(center.indices.sumOf { i ->
                val z = ((window[i] * SCALE - center[i]) / spread[i]).coerceIn(-3.0, 3.0)
                z * z
            } / AXES)
        }
        return when {
            distance <= 1.0 -> FingerPopulationFit.TYPICAL
            distance < 1.5 -> FingerPopulationFit.BORDERLINE
            else -> FingerPopulationFit.UNCOMMON
        }
    }

    /** Fixed-size, versioned summary. Distribute only through a trusted channel. */
    fun encode(): ByteArray {
        val buffer = ByteBuffer.allocate(SIZE)
        buffer.putInt(VERSION)
        buffer.putShort(mode.windowWords.toShort())
        buffer.putShort(writerCount.toShort())
        for (i in center.indices) {
            buffer.putShort(center[i].toShort())
            buffer.putShort(spread[i].toShort())
        }
        buffer.putInt(checksum(buffer.array()))
        return buffer.array()
    }

    companion object {
        private const val VERSION = 0x46505001 // FPP, schema 1
        private const val AXES = 7 // WordWindow without device-dependent pressure
        private const val SCALE = 4
        private const val LIMIT = 256 * SCALE
        private const val SIZE = 8 + AXES * 4 + 4

        /**
         * Offline only. Use 4–64 independent writers with three marks or 24 segmented words
         * each. Choose comparable licensed or consented samples and disjoint evaluation writers.
         * A small aggregate is not an anonymity guarantee. Never publish overlapping updates.
         */
        @JvmStatic
        fun calibrate(mode: HandwritingMode, group: List<FingerWritingBatch>): FingerPopulationProfile? {
            val count = if (mode == HandwritingMode.HANDWRITING) BehaviorMatcher.REQUIRED else 2 * mode.windowWords
            val sums = DoubleArray(AXES)
            val squares = DoubleArray(AXES)
            var n = 0
            val valid = FingerWritingBatch.screenGroup(group, count) { samples ->
                for (window in features(mode, samples) ?: return null) {
                    for (i in sums.indices) {
                        val value = window[i]
                        sums[i] += value
                        squares[i] += value * value
                    }
                    n++
                }
            }
            if (!valid) return null
            val means = DoubleArray(AXES) { sums[it] / n }
            val center = IntArray(AXES) { (means[it] * SCALE).roundToInt() }
            val spread = IntArray(AXES) {
                val variance = squares[it] / n - means[it] * means[it]
                (sqrt(variance.coerceAtLeast(1.0)) * SCALE).roundToInt()
            }
            return FingerPopulationProfile(mode, group.size, center, spread)
        }

        private fun features(mode: HandwritingMode, samples: List<BehaviorSample>): List<DoubleArray>? {
            val mark = mode == HandwritingMode.HANDWRITING
            if (mark && !SignatureImitationDetector(samples.map { it.strokePoints }).hasReferenceMotion) return null
            return samples.chunked(mode.windowWords).map { window ->
                val stats = WordWindow()
                val motion = if (mark) null else StrokeDynamics()
                for (sample in window) {
                    stats.add(sample)
                    motion?.add(sample.strokePoints)
                }
                if (motion != null && motion.features() == null) return null
                val values = stats.finish().copyOf(AXES)
                if (values.any { !it.isFinite() || it * SCALE !in -LIMIT.toDouble()..LIMIT.toDouble() }) return null
                values
            }
        }

        /** Accept a trusted version 1 summary. CRC detects accidental damage only. */
        @JvmStatic
        fun decode(bytes: ByteArray): FingerPopulationProfile? {
            if (bytes.size != SIZE) return null
            val buffer = ByteBuffer.wrap(bytes.copyOf())
            if (buffer.int != VERSION) return null
            val width = buffer.short.toInt()
            val mode = HandwritingMode.values().singleOrNull { it.windowWords == width } ?: return null
            val count = buffer.short.toInt()
            if (count !in FingerWritingBatch.writerCount) return null
            val center = IntArray(AXES)
            val spread = IntArray(AXES)
            for (i in center.indices) {
                center[i] = buffer.short.toInt()
                spread[i] = buffer.short.toInt()
                if (center[i] !in -LIMIT..LIMIT || spread[i] !in SCALE..LIMIT) return null
            }
            if (buffer.int != checksum(buffer.array())) return null
            return FingerPopulationProfile(mode, count, center, spread)
        }

        private fun checksum(bytes: ByteArray): Int =
            CRC32().apply { update(bytes, 0, SIZE - 4) }.value.toInt()
    }
}
