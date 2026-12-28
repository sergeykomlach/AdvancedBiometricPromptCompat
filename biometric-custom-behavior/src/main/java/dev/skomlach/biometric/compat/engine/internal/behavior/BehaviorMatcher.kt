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
    private const val PRACTICE_LOG_TEMPO = HardwarePractice.SMALL_DRIFT

    class EnrollmentStep(
        val samples: List<BehaviorSample>,
        val practiceSample: BehaviorSample? = null,
        private val extension: ExtendedEnrollment? = null,
        val extendedSelection: Boolean = false
    ) {
        val additionalSamplesRequired get() = extension?.remaining ?: if (practiceSample == null) 0 else 1

        fun advance(next: BehaviorSample, source: BehaviorSource, policy: EnrollmentPolicy): EnrollmentStep? {
            if (extension != null) {
                if (policy != EnrollmentPolicy.EXTENDED || source != BehaviorSource.HARDWARE ||
                    next.mode != BehaviorMode.TYPING) return null
                return extension.append(next)
            }
            val step = enrollmentStep(samples, next, source, policy != EnrollmentPolicy.STANDARD, practiceSample)
                ?: return null
            if (policy != EnrollmentPolicy.EXTENDED || practiceSample != null || next.mode != BehaviorMode.TYPING ||
                !hardwareProfile(samples + next, source)
            ) return step
            return ExtendedEnrollment.start(samples + next, step)
        }
    }

    /** Consider replacing the oldest attempt once, and only within this enrollment. */
    fun enrollmentStep(
        previous: List<BehaviorSample>, next: BehaviorSample, source: BehaviorSource,
        adaptive: Boolean, practiceSample: BehaviorSample?
    ): EnrollmentStep? {
        val batch = nextEnrollment(previous, next, source) ?: return null
        if (practiceSample != null) {
            if (!adaptive || !hardwareProfile(batch, source) || duplicates(practiceSample, next, source)) return null
            val original = listOf(practiceSample) + previous
            if (!consistent(original, source)) return null
            // Allow recovery from the observed slowdown, but neither a large overshoot
            // nor continuing drift. Comparing scales requires the same scoring rule.
            val slowdown = timingDrift(previous.first(), previous.last())
            val recovery = timingDrift(previous.last(), next)
            val candidate = calibration(batch)
            if (recovery !in (-slowdown - PRACTICE_LOG_TEMPO)..PRACTICE_LOG_TEMPO ||
                !candidate.variableRhythm || candidate.scale > calibration(original).scale
            ) return EnrollmentStep(original)
        } else if (adaptive && hardwareProfile(batch, source) && hasVariableRhythm(batch)) {
            val retained = batch.drop(1)
            val drift = timingDrift(retained.first(), retained.last())
            if (drift > PRACTICE_LOG_TEMPO && consistent(retained, source))
                return EnrollmentStep(retained, batch.first())
        }
        return EnrollmentStep(batch)
    }

    private fun hardwareProfile(samples: List<BehaviorSample>, source: BehaviorSource) =
        source == BehaviorSource.HARDWARE && samples.size == REQUIRED && samples.first().keyDownTimesMs.size == 10

    private fun timingDrift(before: BehaviorSample, after: BehaviorSample): Double =
        median((1 until after.keyDownTimesMs.size).map { i ->
            ln(interval(after.keyDownTimesMs, i).toDouble() / interval(before.keyDownTimesMs, i))
        })

    // Rounded development-set impostor p90, MEU-Mobile KSD. Advisory evidence only.
    internal fun typingFloor(length: Int, external: Boolean) = when {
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

    /** Only roll the unfinished enrollment window. Never relax the final three-sample checks. */
    fun nextEnrollment(previous: List<BehaviorSample>, next: BehaviorSample, source: BehaviorSource): List<BehaviorSample>? {
        if (previous.size >= REQUIRED || !source.accepts(next.mode)) return null
        val batch = previous + next
        if (consistent(batch, source)) return batch
        if (next.mode == BehaviorMode.TYPING || source == BehaviorSource.RAW || source.external ||
            previous.isEmpty() || previous.any {
                it.mode != next.mode || it.phrase != next.phrase || it.keyDownTimesMs.size != next.keyDownTimesMs.size
            } || !consistent(listOf(next), source) || previous.any { duplicates(it, next, source) }) return null
        // A poorly drawn first signature must not anchor every subsequent attempt.
        val partner = previous.lastOrNull { consistent(listOf(it, next), source) }
        return listOfNotNull(partner, next)
    }

    fun duplicates(a: BehaviorSample, b: BehaviorSample, source: BehaviorSource): Boolean =
        (b.mode != BehaviorMode.SIGNATURE && timingFeatures(a, source.external) == timingFeatures(b, source.external)) ||
            (b.mode != BehaviorMode.TYPING &&
                fingerprintBehaviorSample(a.copy(mode = BehaviorMode.SIGNATURE)) ==
                fingerprintBehaviorSample(b.copy(mode = BehaviorMode.SIGNATURE)))

    /** Caller supplies an immutable, quality-checked snapshot. No self-training on verification. */
    fun consistent(samples: List<BehaviorSample>, source: BehaviorSource): Boolean {
        if (samples.size !in 1..5 || !source.accepts(samples.first().mode)) return false
        val first = samples.first()
        if (samples.any { it.mode != first.mode || it.phrase != first.phrase ||
                it.keyDownTimesMs.size != first.keyDownTimesMs.size }) return false
        // Screening new captures here keeps the storage decoder compatible with old profiles.
        if (first.mode != BehaviorMode.TYPING && samples.any {
                it.strokePoints.isEmpty() || it.strokePoints.first().timestampMs >= it.strokePoints.last().timestampMs
            }) return false
        // Reject duplicates independently in each channel, even when the other channel differs.
        for (index in 1 until samples.size) {
            val sample = samples[index]
            val previous = samples.take(index)
            if (previous.any { duplicates(it, sample, source) }) return false
            if (sample.mode != BehaviorMode.SIGNATURE) {
                if (typingScore(previous, sample, source.external) < (if (source.external) 0.45f else 0.60f))
                    return false
            }
            if (sample.mode != BehaviorMode.TYPING) {
                if (BehaviorScorer.signatureScores(previous, sample).any { it < 0.65f }) return false
            }
        }
        return true
    }

    fun score(references: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource): BehaviorScore =
        score(references, probe, source, modelBound = false)

    fun score(
        references: List<BehaviorSample>, probe: BehaviorSample, source: BehaviorSource, modelBound: Boolean
    ): BehaviorScore {
        if (references.size !in REQUIRED..5 || !source.accepts(probe.mode) ||
            references.any { it.mode != probe.mode || it.phrase != probe.phrase ||
                it.keyDownTimesMs.size != probe.keyDownTimesMs.size })
            return BehaviorScore(0f, reason = BehaviorScoreReason.INCOMPATIBLE_FEATURES)
        val typing = if (probe.mode != BehaviorMode.SIGNATURE) {
            // CMU covers only ten physical keys and three references, never Combined input.
            typingScore(references, probe, source.external, hardwareProfile(references, source), modelBound)
        } else null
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

    // Only enrollment can select the calibration. At least five of nine inter-press
    // intervals must vary by 125 ms or more. A single long pause is insufficient.
    fun hasVariableRhythm(references: List<BehaviorSample>): Boolean {
        val intervals = 1 until references.first().keyDownTimesMs.size
        return intervals.count { i ->
            val fastest = references.minOf { interval(it.keyDownTimesMs, i) }
            val slowest = references.maxOf { interval(it.keyDownTimesMs, i) }
            slowest - fastest >= 125L
        } > intervals.last / 2
    }

    fun typingScore(references: List<BehaviorSample>, probe: BehaviorSample, external: Boolean): Float =
        typingScore(references, probe, external, hardware = false, modelBound = false)

    private fun typingScore(
        references: List<BehaviorSample>, probe: BehaviorSample, external: Boolean,
        hardware: Boolean, modelBound: Boolean
    ): Float {
        val target = timingFeatures(probe, external)
        val vectors = references.map { timingFeatures(it, external) }
        if (target.isEmpty() || vectors.isEmpty() || vectors.any { it.size != target.size }) return 0f
        val profile = if (hardware) calibration(references, vectors) else null
        val keys = probe.keyDownTimesMs.size
        val holds = if (profile?.variableRhythm == true) keys else 0
        val centers = profile?.centers
        // A model's cutoff is calibrated on the previous deterministic candidate population.
        val tempoLimit = when {
            holds == 0 || centers == null -> 0.0
            modelBound -> PRACTICE_LOG_TEMPO
            else -> HardwarePractice.tempoLimit(vectors, centers, target, keys) ?: return 0f
        }
        val tempo = if (centers == null || tempoLimit == 0.0) 0.0 else
            median((holds until target.size).map { target[it] - centers[it] }).coerceIn(-tempoLimit, 0.0)
        var error = 0.0
        var totalWeight = 0.0
        var holdError = 0.0
        var holdWeight = 0.0
        for (i in holds until target.size) {
            val values = vectors.map { it[i] }
            val center = centers?.get(i) ?: median(values)
            val spread = median(values.map { abs(it - center) })
            // Regularize even a zero MAD, so no single interval can dominate the profile.
            val weight = 1.0 / (0.12 + spread)
            error += weight * minOf(1.5, abs(target[i] - center - tempo))
            totalWeight += weight
            if (i == keys - 1) {
                holdError = error
                holdWeight = totalWeight
            }
        }
        val rhythm = error / totalWeight
        if (profile == null || centers == null) return exp(-rhythm).toFloat()
        val conservativeScale = minOf(1.0, profile.scale)
        if (!profile.variableRhythm) {
            val adjustment = practiceAdjustment(vectors, centers, target, keys, holdError / holdWeight, modelBound)
            return exp(-maxOf(0.0, rhythm - adjustment) / conservativeScale).toFloat()
        }
        if (rhythm > 0.45) return 0f
        val dwell = (0 until holds).sumOf { minOf(1.5, abs(target[it] - centers[it])) } / holds
        val relativeError = (2 * dwell + rhythm) / (3 * 0.205)
        // A long time between presses alone is weak evidence. Only grant the extra
        // allowance when both sequences preserve the key-by-key timing pattern.
        val scale = if (tempoLimit == PRACTICE_LOG_TEMPO && profile.scale > 1.0 &&
            (HardwarePractice.correlation(centers, target, 0 until keys) ?: 0.0) >= 0.90 &&
            (HardwarePractice.correlation(centers, target, keys until target.size) ?: 0.0) >= 0.90
        ) profile.scale else conservativeScale
        return exp(ln(typingFloor(holds, external).toDouble()) * relativeError / scale).toFloat()
    }

    // Only three-reference ten-key hardware profiles reach this point.
    private fun practiceAdjustment(
        vectors: List<List<Double>>, centers: List<Double>, target: List<Double>, keys: Int,
        holdError: Double, modelBound: Boolean
    ): Double {
        val intervals = keys until centers.size
        val typical = HardwarePractice.mean(centers, intervals)
        if (typical > HardwarePractice.slowInterval) return 0.0
        val slower = typical > ln(210.0)
        if (slower) {
            if (modelBound) return 0.0
            val holds = 0 until keys
            val spread = HardwarePractice.spread(centers, holds)
            if (spread <= 1e-6 || spread > 0.10 || HardwarePractice.spread(target, holds) <= 1e-6) return 0.0
        }
        val noise = vectors.sumOf { sample ->
            intervals.sumOf { abs(sample[it] - centers[it]) }
        } / (vectors.size * intervals.count())
        val spread = HardwarePractice.spread(centers, intervals, typical)
        // Require practice variation and a distinct rhythm above that noise.
        if (noise < 0.10 || spread < noise + 0.25) return 0.0
        val observed = HardwarePractice.mean(target, intervals)
        val speedup = minOf(ln(if (slower) 180.0 else 165.0), typical) - observed
        // Compact key holds give little positional evidence. Bound the contribution from speed.
        val limitCredit = slower || noise < 0.14 || spread >= HardwarePractice.MAX_SPREAD
        val tempo = if (limitCredit) minOf(speedup, PRACTICE_LOG_TEMPO) else speedup
        val tempoWeight = if (slower) 0.20 else 0.30
        return (0.50 * (0.16 - holdError) + tempoWeight * tempo).coerceIn(-0.045, 0.06)
    }

    class Calibration(val centers: List<Double>, val variableRhythm: Boolean, val scale: Double)

    /** Scale the error budget, never the absolute rhythm guard. No probe enters this calculation. */
    fun calibration(
        references: List<BehaviorSample>,
        vectors: List<List<Double>> = references.map { timingFeatures(it, false) }
    ): Calibration {
        val keys = references.first().keyDownTimesMs.size
        val variableRhythm = hasVariableRhythm(references)
        val centers = vectors.first().indices.map { i -> median(vectors.map { it[i] }) }
        val dwellSpread = vectors.sumOf { sample ->
            (0 until keys).sumOf { abs(sample[it] - centers[it]) }
        } / (keys * vectors.size)
        if (!variableRhythm && dwellSpread <= 0.12) return Calibration(centers, false, 1.0)
        val logPace = median(centers.drop(keys)) - median(centers.take(keys))
        // A short gap relative to dwell leaves less evidence. Penalize noisy dwell estimates.
        val scale = (0.94 + 0.5 * (logPace - 1.0) - maxOf(0.0, dwellSpread - 0.10))
            .coerceIn(0.85, 1.15)
        return Calibration(centers, variableRhythm, scale)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
    }

    private fun interval(events: List<Long>, i: Int) = maxOf(20L, events[i] - events[i - 1])

    internal fun timingFeatures(sample: BehaviorSample, external: Boolean): List<Double> {
        val down = sample.keyDownTimesMs
        val up = sample.keyUpTimesMs
        if (down.size < 3 || down.size != up.size) return emptyList()
        val events = if (external) up else down
        return buildList {
            if (!external) for (i in down.indices) add(ln(maxOf(20L, up[i] - down[i]).toDouble()))
            for (i in 1 until events.size) add(ln(interval(events, i).toDouble()))
        }
    }
}
