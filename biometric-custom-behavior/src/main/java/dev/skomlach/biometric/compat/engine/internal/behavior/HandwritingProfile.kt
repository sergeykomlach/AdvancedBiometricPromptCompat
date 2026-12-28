package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt

/** Local, supplemental evidence only. Never a BehaviorMode, prompt result or authorization grant. */
enum class HandwritingMode(val windowWords: Int) {
    HANDWRITING(1),
    CONTINUOUS_HANDWRITING(12);

    val enrollmentWords: Int get() = BehaviorMatcher.REQUIRED * windowWords

    /**
     * Supply independent trusted captures after consent and primary authentication.
     * Use the same short prompt for fixed input, different words for continuous input.
     * The host owns capture integrity, word boundaries and the actual prompt. No OCR.
     */
    fun enroll(words: List<List<BehaviorPoint>>, tool: HandwritingTool): HandwritingProfile? =
        HandwritingProfile.create(this, words, tool)

    /**
     * Opt in to adaptive fixed-word verification on a stylus. Supply three trusted attempts.
     * Only after [FixedWordEnrollment.NeedsSample], submit the original three and one new
     * attempt from the same authenticated session. Keep the primary route available.
     */
    fun enrollAdaptive(words: List<List<BehaviorPoint>>, tool: HandwritingTool): FixedWordEnrollment =
        if (this == HANDWRITING && tool == HandwritingTool.STYLUS) HandwritingProfile.adaptive(words)
        else FixedWordEnrollment.Rejected

    /**
     * Opt in to extra two-window motion evidence for continuous stylus writing.
     * Requires timed strokes on the same surface. Unsupported modes and tools return null.
     * The same consent and primary authentication requirements as [enroll] apply.
     */
    fun enrollWithPenTurns(words: List<List<BehaviorPoint>>, tool: HandwritingTool): HandwritingProfile? =
        HandwritingProfile.create(this, words, tool, usePenTurns = true)

    /**
     * Opt in to a two-window finger style study on different words. Use the same surface
     * and trusted enrollment as [enroll]. A suggested recovery still returns RECHECK.
     */
    fun enrollWithFingerStyle(words: List<List<BehaviorPoint>>, tool: HandwritingTool): HandwritingProfile? =
        HandwritingProfile.prepare(this, words, tool, false, null, useFingerStyle = true)

    /**
     * Optional comparison only. Supply 36 trusted words and keep the encoder available
     * until close. May collect a second window after a statistical miss. A proposed
     * recovery still returns RECHECK. See [HandwritingProfile.writerRecoverySuggested].
     */
    fun enrollWithWriterEmbedding(
        words: List<List<BehaviorPoint>>, tool: HandwritingTool, model: WriterEmbedding
    ): HandwritingProfile? = HandwritingProfile.prepare(this, words, tool, true, model)
}

enum class HandwritingTool { FINGER, STYLUS }
enum class HandwritingSignal { COLLECTING, CONSISTENT, RECHECK, UNAVAILABLE }

/**
 * Repeatability of trusted finger samples. This cannot measure impostor risk or authorize
 * access. Offer primary authentication without requiring another drawing in every state.
 */
enum class FingerProfileSuitability {
    REPEATABLE,
    UNSTABLE,
    INSUFFICIENT_DATA
}

sealed class FixedWordEnrollment {
    class Ready internal constructor(val profile: HandwritingProfile) : FixedWordEnrollment()
    object NeedsSample : FixedWordEnrollment()
    object Rejected : FixedWordEnrollment()
}

/**
 * One owner, writing surface and foreground session. Call off the UI thread, in capture order.
 * Close on focus loss, cancellation, device/account change, opt-out or session end.
 * Continuous input retains only unordered statistics and bounded replay fingerprints.
 */
class HandwritingProfile private constructor(
    private val mode: HandwritingMode,
    private val tool: HandwritingTool
) : AutoCloseable {
    private val source = if (tool == HandwritingTool.STYLUS) BehaviorSource.STYLUS else BehaviorSource.FINGER
    private val references = mutableListOf<BehaviorSample>()
    private val motions = mutableListOf<FixedWordMotion?>()
    private var recovered = false
    private val windows = mutableListOf<WritingWindow>()
    private val enrolled = mutableSetOf<Long>()
    private val recent = linkedSetOf<Long>()
    private val pending = WordWindow()
    private var turns: PenTurns? = null
    private var evidence: ContinuousEvidence? = null
    private var fingerStyle: FingerStyle? = null
    /** Enrollment-only advice for [HandwritingMode.enrollWithFingerStyle]. Null after close. */
    var fingerSuitability: FingerProfileSuitability? = null
        @Synchronized get
        private set
    private var evaluating = false
    private var closed = false

    internal companion object {
        fun adaptive(words: List<List<BehaviorPoint>>): FixedWordEnrollment {
            val required = BehaviorMatcher.REQUIRED
            val rejected = FixedWordEnrollment.Rejected
            if (words.size !in required..required + 1) return rejected
            val profile = HandwritingProfile(HandwritingMode.HANDWRITING, HandwritingTool.STYLUS)
            val samples = words.map { profile.trusted(it) ?: return rejected }
            val initial = samples.take(required)
            val motions = samples.map { FixedWordMotion.from(it) }
            val indices = if (BehaviorMatcher.consistent(initial, profile.source)) {
                if (samples.size != required) return rejected
                initial.indices.toList()
            } else {
                // Only a pair that already supports itself can justify asking for a fourth word.
                // Select it solely from the first three trusted samples.
                val pair = initial.indices.mapNotNull { skip ->
                    val kept = initial.indices.filter { it != skip }
                    val (a, b) = kept
                    val first = motions[a] ?: return@mapNotNull null
                    val second = motions[b] ?: return@mapNotNull null
                    if (!BehaviorMatcher.consistent(kept.map(initial::get), profile.source)) return@mapNotNull null
                    val shape = BehaviorScorer.signatureScores(listOf(initial[a]), initial[b]).single()
                    val cost = first.compare(second, shape) ?: return@mapNotNull null
                    if (cost.supports()) kept to cost.total else null
                }.minByOrNull { it.second }?.first ?: return rejected
                if (samples.size == required) return FixedWordEnrollment.NeedsSample
                val triple = pair + samples.lastIndex
                if (!BehaviorMatcher.consistent(triple.map(samples::get), profile.source)) return rejected
                profile.recovered = true
                triple
            }
            indices.mapTo(profile.references, samples::get)
            indices.mapTo(profile.motions, motions::get)
            return FixedWordEnrollment.Ready(profile)
        }

        @JvmOverloads
        fun create(
            mode: HandwritingMode, words: List<List<BehaviorPoint>>, tool: HandwritingTool,
            usePenTurns: Boolean = false
        ): HandwritingProfile? = prepare(mode, words, tool, usePenTurns, null)

        fun prepare(
            mode: HandwritingMode, words: List<List<BehaviorPoint>>, tool: HandwritingTool,
            usePenTurns: Boolean, model: WriterEmbedding?
        ): HandwritingProfile? = prepare(mode, words, tool, usePenTurns, model, false)

        fun prepare(
            mode: HandwritingMode, words: List<List<BehaviorPoint>>, tool: HandwritingTool,
            usePenTurns: Boolean, model: WriterEmbedding?, useFingerStyle: Boolean
        ): HandwritingProfile? {
            if (words.size != mode.enrollmentWords) return null
            val profile = HandwritingProfile(mode, tool)
            if (useFingerStyle) {
                if (mode != HandwritingMode.CONTINUOUS_HANDWRITING || tool != HandwritingTool.FINGER ||
                    usePenTurns || model != null) return null
                profile.fingerStyle = FingerStyle(profile.windows)
            }
            if (usePenTurns) {
                if (mode != HandwritingMode.CONTINUOUS_HANDWRITING || tool != HandwritingTool.STYLUS) return null
                profile.turns = PenTurns(withSpeed = model?.temporal == false, temporal = model?.temporal == true)
            }
            for (points in words) {
                val sample = profile.trusted(points) ?: return null
                if (mode == HandwritingMode.HANDWRITING) {
                    profile.references += sample
                } else {
                    val window = profile.append(sample) ?: continue
                    if (usePenTurns && window.directions == null) return null
                    profile.windows += window
                }
            }
            if (mode == HandwritingMode.HANDWRITING) {
                if (!BehaviorMatcher.consistent(profile.references, profile.source)) return null
            } else {
                if (profile.windows.any { a -> profile.windows.any { b -> a.styleDistance(b) > 2.0 } }) return null
                val evidence = ContinuousEvidence(profile.windows, model)
                if (!evidence.prepare()) return null
                if (useFingerStyle) {
                    profile.fingerSuitability = when {
                        profile.windows.any { it.dynamics == null } -> FingerProfileSuitability.INSUFFICIENT_DATA
                        evidence.repeatableStyle() -> FingerProfileSuitability.REPEATABLE
                        else -> FingerProfileSuitability.UNSTABLE
                    }
                }
                profile.evidence = evidence
            }
            return profile
        }

        internal fun capture(points: List<BehaviorPoint>): BehaviorSample? {
            if (points.size !in 1..BehaviorSample.MAX_SIGNATURE_POINTS) return null
            val sample = BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), points.toList())
            val trace = sample.strokePoints
            if (!sample.hasValidStructure() || !sample.hasRequiredDataForMode() ||
                trace.last().timestampMs - trace.first().timestampMs !in 1L..30_000L ||
                sample.qualityIssue() != BehaviorQualityIssue.NONE
            ) return null
            var timedInk = false
            for (i in 1 until trace.size) {
                val a = trace[i - 1]
                val b = trace[i]
                if (b.strokeId < a.strokeId) return null
                if (a.strokeId == b.strokeId && b.timestampMs > a.timestampMs) timedInk = true
            }
            return sample.takeIf { timedInk }
        }
    }

    private fun replayKey(sample: BehaviorSample) =
        if (fingerStyle == null) fingerprintBehaviorSample(sample) else fingerprintFingerPath(sample)

    private fun trusted(points: List<BehaviorPoint>) =
        capture(points)?.takeIf { enrolled.add(replayKey(it)) }

    private fun append(sample: BehaviorSample): WritingWindow? {
        pending.add(sample)
        turns?.add(sample.strokePoints)
        fingerStyle?.motion?.add(sample.strokePoints)
        if (pending.count < mode.windowWords) return null
        val style = pending.finish()
        return turns?.window(style) ?: WritingWindow(style, null).also { window ->
            fingerStyle?.motion?.let {
                window.dynamics = it.features()
                it.clear()
            }
        }
    }

    /**
     * Study diagnostic for the last completed attempt, reset by the next word or close.
     * Never promote a RECHECK based on this flag. It has produced false matches.
     */
    val writerRecoverySuggested: Boolean
        @Synchronized get() = !closed && pending.count == 0 && evidence?.proposedRecovery == true

    /** Advisory only, reset by the next word or close. Never use to authorize a session. */
    val fingerStyleRecoverySuggested: Boolean
        @Synchronized get() = !closed && pending.count == 0 && fingerStyle?.suggested == true

    /** Bad input invalidates the entire session. Verification never changes the enrolled baseline. */
    @Synchronized
    fun observe(points: List<BehaviorPoint>, tool: HandwritingTool): HandwritingSignal {
        val sample = if (!closed && !evaluating && this.tool == tool) capture(points) else null
        if (sample == null) return unavailable()
        val key = replayKey(sample)
        if (key in enrolled || !recent.add(key)) return unavailable()
        if (recent.size > 2 * mode.windowWords) recent.remove(recent.first())
        val consistent = when (mode) {
            HandwritingMode.HANDWRITING -> matchesWord(sample)
            HandwritingMode.CONTINUOUS_HANDWRITING -> {
                val probe = append(sample) ?: return HandwritingSignal.COLLECTING
                evaluating = true
                val result = try {
                    val baseline = checkNotNull(evidence)
                    val signal = baseline.observe(probe)
                    fingerStyle?.observe(probe, signal, baseline) ?: signal
                } finally {
                    evaluating = false
                }
                return if (closed || result == HandwritingSignal.UNAVAILABLE) unavailable() else result
            }
        }
        return if (consistent) HandwritingSignal.CONSISTENT else HandwritingSignal.RECHECK
    }

    private fun matchesWord(sample: BehaviorSample): Boolean {
        // An unstable enrollment has no legacy baseline. Require the two complete stroke votes.
        if (!recovered) {
            val score = BehaviorMatcher.score(references, sample, source)
            if (BehaviorMatcher.matches(score, sample, source)) return true
        }
        if (source != BehaviorSource.STYLUS) return false
        val shapes = BehaviorScorer.signatureScores(references, sample)
        if (!recovered && corroborated(references, sample, shapes)) return true
        if (motions.isEmpty()) return false
        val target = FixedWordMotion.from(sample) ?: return false
        return motions.indices.count { i -> motions[i]?.compare(target, shapes[i])?.supports() == true } >= 2
    }

    private fun unavailable(): HandwritingSignal {
        close()
        return HandwritingSignal.UNAVAILABLE
    }

    @Synchronized
    override fun close() {
        closed = true
        evidence?.clear()
        evidence = null
        fingerStyle = null
        fingerSuitability = null
        references.clear()
        motions.clear()
        windows.clear()
        pending.clear()
        turns?.clear()
        enrolled.clear()
        recent.clear()
    }
}

/**
 * Ignore letter direction and aspect ratio. Compare only aggregate pace, bend, down-time
 * fraction, height and relative speed and turning at each of twelve stroke phases.
 * Each window must independently fit at least two of the same trusted windows.
 */
private class FingerStyle(private val references: List<WritingWindow>) {
    val motion = StrokeDynamics()
    private var pending: Set<Int>? = null
    var suggested = false
        private set

    fun observe(probe: WritingWindow, signal: HandwritingSignal, baseline: ContinuousEvidence): HandwritingSignal {
        suggested = false
        val previous = pending
        pending = null
        if (signal == HandwritingSignal.CONSISTENT || signal == HandwritingSignal.UNAVAILABLE) return signal
        val votes = references.indices.filterTo(mutableSetOf()) { supports(references[it], probe) }
        if (previous != null) {
            // The second window can be the baseline's first tentative match after a miss.
            // Never carry that half of a comparison into a new pair.
            baseline.clear()
            suggested = previous.intersect(votes).size >= 2
            return HandwritingSignal.RECHECK
        }
        pending = votes
        return HandwritingSignal.COLLECTING
    }

    private val axes = intArrayOf(0, 3, 4, 5)

    // Freeze a personal limit before any probes. Never expand it beyond the global
    // ceiling, even for a highly variable enrollment. Missing motion gives no vote.
    private fun motionLimit(): Double {
        val refs = references.map { it.dynamics ?: return -1.0 }
        val distances = refs.indices.flatMap { i ->
            (0 until i).map { j -> StrokeDynamics.motionDistanceSquared(refs[i], refs[j]) }
        }
        return minOf(0.24 * 0.24, distances.sorted()[1])
    }

    private val limit by lazy(LazyThreadSafetyMode.NONE) { motionLimit() }

    private fun supports(ref: WritingWindow, probe: WritingWindow): Boolean {
        val a = ref.dynamics ?: return false
        val b = probe.dynamics ?: return false
        var error = 0.0
        for (i in axes) {
            val delta = ref.style[i] - probe.style[i]
            if (abs(delta) > 1.5) return false
            error += delta * delta
        }
        if (error > axes.size * 0.55 * 0.55) return false
        return StrokeDynamics.motionDistanceSquared(a, b) <= limit
    }
}

// Match whole words against individual references. Never combine one writer's speed
// with another reference's shape. Finger contact needs its own calibration.
private fun corroborated(refs: List<BehaviorSample>, probe: BehaviorSample, shapes: List<Float>): Boolean {
    val plausible = shapes.count { it >= 0.84f }
    if (plausible < 2) return false
    // A device without a variable pressure channel supplies less evidence.
    // Require unanimous reference support in that case.
    fun pressureVaries(sample: BehaviorSample): Boolean {
        val first = sample.strokePoints.first().pressure ?: return false
        return sample.strokePoints.all { it.pressure != null } && sample.strokePoints.any { it.pressure != first }
    }
    val required = if (pressureVaries(probe) && refs.all(::pressureVaries)) 2 else refs.size
    if (plausible < required) return false
    val target = SignatureMotion.from(probe.strokePoints) ?: return false
    val style = WordWindow().apply { add(probe) }.finish()
    fun lifts(sample: BehaviorSample) = sample.strokePoints.run {
        (1 until size).count { get(it).strokeId != get(it - 1).strokeId }
    }
    val strokes = lifts(probe)
    var votes = 0
    for ((i, ref) in refs.withIndex()) {
        if (shapes[i] < 0.84f || lifts(ref) != strokes) continue
        val motion = SignatureMotion.from(ref.strokePoints) ?: continue
        if (abs(ln(target.durationMs / motion.durationMs)) > 0.18 || target.distanceTo(motion) > 0.32) continue
        val other = WordWindow().apply { add(ref) }.finish()
        if (handwritingDistance(style, other) <= 0.8 && ++votes == required) return true
    }
    return false
}

/** Averages over pen-down motion only. No coordinates, stroke order or per-word vectors survive add. */
internal class WordWindow {
    private val sums = DoubleArray(8)
    var count = 0
        private set

    fun add(sample: BehaviorSample) {
        val points = sample.strokePoints
        var length = 0.0
        var vertical = 0.0
        var slant = 0.0
        var bend = 0.0
        var travelTime = 0L
        var lastX = 0.0
        var lastY = 0.0
        var changes = 0
        var previous = points.first()
        for (p in points) {
            val dx = (p.x - previous.x).toDouble()
            val dy = (p.y - previous.y).toDouble()
            val gap = p.timestampMs - previous.timestampMs
            val down = p.strokeId == previous.strokeId
            previous = p
            if (!down) {
                lastX = 0.0
                lastY = 0.0
                continue
            }
            travelTime += gap
            val step = hypot(dx, dy)
            if (step == 0.0) continue
            length += step
            vertical += abs(dy)
            slant += dx * dy / step
            if (lastX != 0.0 || lastY != 0.0) {
                bend += 1 - (dx * lastX + dy * lastY) / step
                changes++
            }
            lastX = dx / step
            lastY = dy / step
        }
        val duration = (points.last().timestampMs - points.first().timestampMs).toDouble()
        val height = (points.maxOf { it.y } - points.minOf { it.y }).toDouble()
        val width = (points.maxOf { it.x } - points.minOf { it.x }).toDouble()
        // Fixed physical scales. Probe observations cannot expand the allowed variation.
        sums[0] += ln(length / travelTime.coerceAtLeast(1)) / 0.18
        sums[1] += vertical / length / 0.05
        sums[2] += slant / length / 0.04
        sums[3] += ln(0.01 + bend / changes.coerceAtLeast(1)) / 0.28
        sums[4] += travelTime / duration / 0.07
        sums[5] += ln(1 + height) / 0.18
        sums[6] += ln(length / (1 + width)) / 0.18
        val contact = points.mapNotNull { it.pressure }
        if (contact.isNotEmpty()) sums[7] += contact.average() / 0.08
        count++
    }

    fun finish(): DoubleArray = DoubleArray(sums.size) { sums[it] / count }.also { clear() }

    fun clear() {
        count = 0
        sums.fill(0.0)
    }
}

internal fun handwritingDistance(a: DoubleArray, b: DoubleArray): Double =
    sqrt(a.indices.sumOf { i ->
        val delta = a[i] - b[i]
        delta * delta
    } / a.size)
