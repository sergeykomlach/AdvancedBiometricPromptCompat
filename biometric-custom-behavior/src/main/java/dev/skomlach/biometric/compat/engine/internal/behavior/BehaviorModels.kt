package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln

/** Independent calibration domains. Time features never include key codes or text. */
enum class BehaviorChannel(val inputSize: Int) {
    TOUCH_KEYS(40), HARDWARE_KEYS(40), FINGER(8), STYLUS(8)
}

/** Optional application-owned veto. Install once at startup, before enrolling any profiles. */
object BehaviorModels {
    internal val registry = BehaviorModelRegistry()

    /**
     * The digest identifies the exact locally trusted model. The callback runs on the
     * authentication worker and must not retain its sensitive transient input.
     * A model may reject a deterministic match, never grant one.
     */
    @JvmStatic
    fun install(channel: BehaviorChannel, sha256: String, threshold: Float, classify: (FloatArray) -> Float) {
        registry.install(channel, sha256, threshold, classify)
    }
}

internal class BehaviorModelRegistry {
    private class Entry(val id: String, val threshold: Float, val classify: (FloatArray) -> Float)
    private val entries = mutableMapOf<BehaviorChannel, Entry>()

    @Synchronized fun install(channel: BehaviorChannel, digest: String, threshold: Float, classify: (FloatArray) -> Float) {
        require(digest.matches(Regex("[0-9a-f]{64}")) && threshold > 0f && threshold <= 1f)
        check(channel !in entries) { "Behavior model already installed" }
        entries[channel] = Entry("${channel.name}:$digest:${threshold.toBits()}", threshold, classify)
    }

    @Synchronized private fun selected(source: BehaviorSource, sample: BehaviorSample) =
        channels(source, sample).mapNotNull { channel -> entries[channel]?.let { channel to it } }

    fun policy(source: BehaviorSource, sample: BehaviorSample): String? =
        selected(source, sample).takeIf { it.isNotEmpty() }?.joinToString(",") { it.second.id }

    fun verify(policy: String?, source: BehaviorSource, refs: List<BehaviorSample>, probe: BehaviorSample): Boolean =
        assess(policy, source, refs, probe) == BehaviorVerdict.RECOGNIZED

    fun assess(
        policy: String?, source: BehaviorSource, refs: List<BehaviorSample>, probe: BehaviorSample
    ): BehaviorVerdict {
        val models = if (policy == null) emptyList() else selected(source, refs.first())
        if (policy != null) check(models.joinToString(",") { it.second.id } == policy) {
            "Enrolled behavior model unavailable"
        }
        val deterministic = BehaviorMatcher.score(refs, probe, source, modelBound = policy != null)
        if (deterministic.reason != BehaviorScoreReason.OK) return BehaviorVerdict.INSUFFICIENT_DATA
        if (!BehaviorMatcher.matches(deterministic, probe, source)) return BehaviorVerdict.REJECTED
        val confirmed = models.all { (channel, model) ->
            val input = BehaviorFeatures.input(channel, refs, probe)
            try {
                val score = model.classify(input)
                check(score in 0f..1f) { "Invalid behavior model output" }
                score >= model.threshold
            } catch (_: Exception) {
                // Do not propagate potentially sensitive callback messages into diagnostics.
                throw IllegalStateException("Behavior inference unavailable")
            } catch (_: LinkageError) {
                throw IllegalStateException("Behavior runtime unavailable")
            } finally {
                input.fill(0f)
            }
        }
        return if (confirmed) BehaviorVerdict.RECOGNIZED else BehaviorVerdict.REJECTED
    }

    companion object {
        // Keep the input schema and threshold in the versioned contract. Legacy v3 has no veto.
        private fun channels(source: BehaviorSource, sample: BehaviorSample): List<BehaviorChannel> = buildList {
            if (source == BehaviorSource.RAW || source.external) return@buildList
            if (sample.mode != BehaviorMode.SIGNATURE && sample.keyDownTimesMs.size == 10) {
                add(if (source.hardwareTyping) BehaviorChannel.HARDWARE_KEYS else BehaviorChannel.TOUCH_KEYS)
            }
            if (sample.mode != BehaviorMode.TYPING) {
                add(when (source) {
                    BehaviorSource.STYLUS, BehaviorSource.KEYS_STYLUS, BehaviorSource.HARDWARE_STYLUS ->
                        BehaviorChannel.STYLUS
                    else -> BehaviorChannel.FINGER
                })
            }
        }

        fun validPolicy(value: String, source: BehaviorSource, sample: BehaviorSample): Boolean {
            val allowed = channels(source, sample)
            val parts = value.split(',', limit = 3)
            if (parts.size !in 1..allowed.size) return false
            var last = -1
            for (part in parts) {
                val fields = part.split(':', limit = 4)
                if (fields.size != 3 || !fields[1].matches(Regex("[0-9a-f]{64}"))) return false
                val index = allowed.indexOfFirst { it.name == fields[0] }
                val threshold = Float.fromBits(fields[2].toIntOrNull() ?: return false)
                if (index <= last || !(threshold > 0f && threshold <= 1f)) return false
                last = index
            }
            return true
        }
    }
}

/** One extraction path for Android inference and the offline training pipeline. */
internal object BehaviorFeatures {
    fun input(channel: BehaviorChannel, refs: List<BehaviorSample>, probe: BehaviorSample): FloatArray {
        require(refs.size == BehaviorMatcher.REQUIRED)
        val result = when (channel) {
            BehaviorChannel.TOUCH_KEYS, BehaviorChannel.HARDWARE_KEYS -> {
                val samples = refs + probe
                require(samples.all { it.keyDownTimesMs.size == 10 && it.keyUpTimesMs.size == 10 })
                val series = samples.map { BehaviorMatcher.timingFeatures(it, false) }
                // Each position has dwell and down-to-down deviation and reference spread.
                val result = FloatArray(channel.inputSize)
                for (position in 0 until 10) {
                    for (offset in 0..1) {
                        if (offset == 1 && position == 0) continue
                        val index = if (offset == 0) position else 9 + position
                        val values = series.take(3).map { it[index] }.sorted()
                        val start = position * 4 + offset * 2
                        result[start] = (series.last()[index] - values[1]).toFloat()
                        result[start + 1] = (values.last() - values.first()).toFloat()
                    }
                }
                result
            }
            BehaviorChannel.FINGER, BehaviorChannel.STYLUS -> {
                val distances = signatureDistances(refs, probe)
                val lifts = probe.strokePoints.zipWithNext().count { (a, b) -> a.strokeId != b.strokeId }
                val liftDistances = refs.map { ref ->
                    abs(lifts - ref.strokePoints.zipWithNext().count { (a, b) -> a.strokeId != b.strokeId })
                }
                (distances + liftDistances.min().toDouble() + liftDistances.average()).map { it.toFloat() }.toFloatArray()
            }
        }
        require(result.size == channel.inputSize && result.all(Float::isFinite))
        return result
    }

    fun signatureDistances(refs: List<BehaviorSample>, sample: BehaviorSample): List<Double> {
        fun motion(s: BehaviorSample) = requireNotNull(SignatureMotion.from(s.strokePoints))
        val target = motion(sample)
        val enrolled = refs.map(::motion)
        return listOf(
            BehaviorScorer.signatureScores(refs, sample).map { 1.0 - it },
            enrolled.map { it.distanceTo(target) },
            enrolled.map { abs(ln(it.durationMs / target.durationMs)) }
        ).flatMap { listOf(it.min(), it.average()) }
    }
}
