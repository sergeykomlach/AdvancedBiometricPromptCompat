package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** Only the capture controller assigns a measured source. Never deserialize it from caller extras. */
internal enum class BehaviorSource(val external: Boolean = false) {
    KEYS, TEXT(true), FINGER, STYLUS, KEYS_FINGER, KEYS_STYLUS, TEXT_FINGER(true), TEXT_STYLUS(true), RAW,
    HARDWARE, HARDWARE_FINGER, HARDWARE_STYLUS;

    // Physical releases are stored in press order so each key retains its own dwell time.
    val hardwareTyping: Boolean
        get() = this == HARDWARE || this == HARDWARE_FINGER || this == HARDWARE_STYLUS

    fun accepts(mode: BehaviorMode): Boolean = when (this) {
        KEYS, TEXT, HARDWARE -> mode == BehaviorMode.TYPING
        FINGER, STYLUS -> mode == BehaviorMode.SIGNATURE
        RAW -> true
        else -> mode == BehaviorMode.COMBINED
    }
}

internal object BehaviorMatcher {
    const val REQUIRED = 3
    private const val COMBINED_MIN = 0.83f

    // Rounded development-set impostor p90, MEU-Mobile KSD. Advisory evidence only.
    private fun typingFloor(length: Int, external: Boolean) = when {
        external -> if (length < 10) 0.82f else 0.78f
        else -> if (length < 10) 0.825f else 0.80f
    }

    fun meetsFloors(typing: Float, signature: Float, length: Int, external: Boolean) =
        typing >= typingFloor(length, external) && signature >= BehaviorSignatureMatcher.MIN_SCORE

    fun matches(score: BehaviorScore, probe: BehaviorSample, source: BehaviorSource): Boolean {
        if (score.reason != BehaviorScoreReason.OK || !source.accepts(probe.mode)) return false
        val length = probe.keyDownTimesMs.size
        return when (probe.mode) {
            BehaviorMode.TYPING -> score.total >= typingFloor(length, source.external)
            BehaviorMode.SIGNATURE -> score.total >= BehaviorSignatureMatcher.MIN_SCORE
            BehaviorMode.COMBINED -> score.total >= COMBINED_MIN &&
                meetsFloors(score.typing ?: return false, score.signature ?: return false, length, source.external)
        }
    }

    /** Caller supplies an immutable, quality-checked snapshot. No self-training on verification. */
    fun consistent(samples: List<BehaviorSample>, source: BehaviorSource): Boolean {
        if (samples.size !in 1..5 || !source.accepts(samples.first().mode)) return false
        val first = samples.first()
        if (samples.any { it.mode != first.mode || it.phrase != first.phrase ||
                it.keyDownTimesMs.size != first.keyDownTimesMs.size }) return false
        // Reject duplicates independently in each channel, even when the other channel differs.
        for (index in 1 until samples.size) {
            val sample = samples[index]
            val previous = samples.take(index)
            if (sample.mode != BehaviorMode.SIGNATURE) {
                val other = timingFeatures(sample, source.external)
                if (previous.any { timingFeatures(it, source.external) == other }) return false
                if (typingScore(previous, sample, source.external) < (if (source.external) 0.45f else 0.60f))
                    return false
            }
            if (sample.mode != BehaviorMode.TYPING) {
                val id = fingerprintBehaviorSample(sample.copy(mode = BehaviorMode.SIGNATURE))
                if (previous.any { fingerprintBehaviorSample(it.copy(mode = BehaviorMode.SIGNATURE)) == id })
                    return false
                if (BehaviorScorer.signatureScores(previous, sample).any { it < 0.65f }) return false
            }
        }
        return true
    }

    fun score(references: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource): BehaviorScore {
        if (references.size !in REQUIRED..5 || !source.accepts(probe.mode) ||
            references.any { it.mode != probe.mode || it.phrase != probe.phrase ||
                it.keyDownTimesMs.size != probe.keyDownTimesMs.size })
            return BehaviorScore(0f, reason = BehaviorScoreReason.INCOMPATIBLE_FEATURES)
        val typing = if (probe.mode != BehaviorMode.SIGNATURE)
            typingScore(references, probe, source.external) else null
        val signature = if (probe.mode != BehaviorMode.TYPING) {
            BehaviorSignatureMatcher.score(references, probe, source)
        } else null
        val total = when {
            typing == null -> requireNotNull(signature)
            signature == null -> typing
            !meetsFloors(typing, signature, probe.keyDownTimesMs.size, source.external) -> 0f
            else -> typing * 0.45f + signature * 0.55f
        }
        return BehaviorScore(total, typing, signature)
    }

    fun typingScore(references: List<BehaviorSample>, probe: BehaviorSample, external: Boolean): Float {
        val target = timingFeatures(probe, external)
        val vectors = references.map { timingFeatures(it, external) }
        if (target.isEmpty() || vectors.isEmpty() || vectors.any { it.size != target.size }) return 0f
        var error = 0.0
        var totalWeight = 0.0
        for (i in target.indices) {
            val values = vectors.map { it[i] }
            val center = median(values)
            val spread = median(values.map { abs(it - center) })
            // Regularize even a zero MAD, so no single interval can dominate the profile.
            val weight = 1.0 / (0.12 + spread)
            error += weight * minOf(1.5, abs(target[i] - center))
            totalWeight += weight
        }
        return exp(-error / totalWeight).toFloat()
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
    }

    private fun timingFeatures(sample: BehaviorSample, external: Boolean): List<Double> {
        val down = sample.keyDownTimesMs
        val up = sample.keyUpTimesMs
        if (down.size < 3 || down.size != up.size) return emptyList()
        val events = if (external) up else down
        return buildList {
            if (!external) for (i in down.indices) add(ln(maxOf(20L, up[i] - down[i]).toDouble()))
            for (i in 1 until events.size) add(ln(maxOf(20L, events[i] - events[i - 1]).toDouble()))
        }
    }
}
