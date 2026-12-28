package dev.skomlach.biometric.compat.engine.internal.behavior

/**
 * Optional, single-use stylus evidence for an already authenticated owner.
 * Capture the indicated prompts on one surface with consent. The host supplies opaque IDs
 * from trusted enrollment records and independently authenticates every session. IDs alone
 * do not establish identity. Never learn from verification input or persist traces here.
 * Run off the UI thread. Close on interruption and offer an accessible primary route.
 */
class FixedWordChallenge private constructor(
    private val prompts: List<Long>,
    private val profiles: MutableList<FixedWordEvidence>
) : AutoCloseable {
    class Word(val promptId: Long, val samples: List<List<BehaviorPoint>>)

    class TrustedSession(
        val ownerId: Long,
        val surfaceId: Long,
        val sessionId: Long,
        val tool: HandwritingTool,
        val first: Word,
        val second: Word? = null
    )

    /** A single independently trusted session, in the host's fixed challenge order. */
    class SequenceSession(
        val ownerId: Long,
        val surfaceId: Long,
        val sessionId: Long,
        val tool: HandwritingTool,
        val words: List<Word>
    )

    companion object {
        /** Supply three examples per prompt, or two sessions of one or two examples each. */
        @JvmStatic
        @JvmOverloads
        fun enroll(initial: TrustedSession, later: TrustedSession? = null): FixedWordChallenge? {
            fun TrustedSession.sequence() =
                SequenceSession(ownerId, surfaceId, sessionId, tool, listOfNotNull(first, second))
            return prepare(initial.sequence(), later?.sequence())
        }

        /** Opt in to at most three, four or five distinct prompts. The same enrollment rules apply. */
        @JvmStatic
        @JvmOverloads
        fun enrollSequence(initial: SequenceSession, later: SequenceSession? = null): FixedWordChallenge? {
            if (initial.words.size !in 3..5) return null
            return prepare(initial, later)
        }

        private fun prepare(initial: SequenceSession, later: SequenceSession?): FixedWordChallenge? {
            if (initial.tool != HandwritingTool.STYLUS) return null
            val words = initial.words.toList()
            if (later != null && (initial.ownerId != later.ownerId || initial.surfaceId != later.surfaceId ||
                    initial.sessionId == later.sessionId || initial.tool != later.tool ||
                    words.size != later.words.size)
            ) return null
            val prompts = words.map { it.promptId }
            if (prompts.distinct().size != prompts.size) return null
            val extra = later?.words?.toList()
            if (extra != null && (extra.map { it.promptId } != prompts || extra.any { it.samples.isEmpty() }))
                return null
            val profiles = mutableListOf<FixedWordEvidence>()
            for ((index, word) in words.withIndex()) {
                val profile = FixedWordEvidence.create(word.samples, extra?.get(index)?.samples.orEmpty())
                if (profile == null || profiles.any { it.overlaps(profile) }) {
                    profile?.close()
                    profiles.forEach { it.close() }
                    return null
                }
                profiles += profile
            }
            return FixedWordChallenge(prompts, profiles)
        }
    }

    private val seen = mutableSetOf<Long>()
    private val progress = WordProgress(prompts.size)

    /** The host should request only this prompt. Null after cancellation or any terminal signal. */
    val nextPromptId: Long?
        @Synchronized get() = if (profiles.isEmpty()) null else prompts.getOrNull(progress.used)

    /** Only COLLECTING permits another input. No probing or skipping other enrolled prompts. */
    @Synchronized
    fun observe(promptId: Long, points: List<BehaviorPoint>, tool: HandwritingTool): HandwritingSignal {
        if (promptId != nextPromptId || tool != HandwritingTool.STYLUS) return unavailable()
        val sample = HandwritingProfile.capture(points) ?: return unavailable()
        val key = fingerprintBehaviorSample(sample)
        if (!seen.add(key) || profiles.any { it.enrolled(key) }) return unavailable()
        val result = profiles[progress.used].assess(sample) ?: return unavailable()
        val signal = progress.add(result)
        if (signal != HandwritingSignal.COLLECTING) close()
        return signal
    }

    private fun unavailable(): HandwritingSignal {
        close()
        return HandwritingSignal.UNAVAILABLE
    }

    @Synchronized
    override fun close() {
        profiles.forEach { it.close() }
        profiles.clear()
        seen.clear()
    }
}

/** One bounded attempt. Only the original borderline route can finish on word two. */
internal class WordProgress(private val limit: Int) {
    var used = 0
        private set
    private var borderlineStart = false
    private var matches = 0
    private var strictMatches = 0

    fun add(word: FixedWordEvidence.Result): HandwritingSignal {
        check(used < limit)
        used++
        if (used == 1) {
            borderlineStart = word.borderline
            val initial = word.start(limit > 1)
            if (initial != HandwritingSignal.RECHECK || limit < 3 || !word.plausible) return initial
            return HandwritingSignal.COLLECTING
        }
        if (used == 2 && borderlineStart && word.confirms) return HandwritingSignal.CONSISTENT
        if (!word.matched && !word.plausible) return HandwritingSignal.RECHECK
        if (word.matched) matches++
        if (word.confirms) strictMatches++
        // Ordinary matches alone cannot accumulate into a positive decision.
        // With a weaker first word, both subsequent votes need independent timing support.
        val requiredStrict = if (borderlineStart) 1 else 2
        if (matches >= 2 && strictMatches >= requiredStrict) return HandwritingSignal.CONSISTENT
        val remaining = limit - used
        return if (matches + remaining >= 2 && strictMatches + remaining >= requiredStrict)
            HandwritingSignal.COLLECTING
        else HandwritingSignal.RECHECK
    }
}

/** One frozen stylus prompt. Additional evidence never feeds back into enrollment. */
internal class FixedWordEvidence private constructor(
    private val original: HandwritingProfile,
    private val references: List<BehaviorSample>,
    private val split: Int
) : AutoCloseable {
    private val motions = references.map(FixedWordMotion::from)
    private val weights = FixedWordMotion.stability(motions.take(BehaviorMatcher.REQUIRED))
    private val keys = references.map(::fingerprintBehaviorSample)
    val hasFourth get() = keys.size > BehaviorMatcher.REQUIRED
    fun enrolled(key: Long) = key in keys
    fun overlaps(other: FixedWordEvidence) = keys.any(other::enrolled)

    class Result(
        val baseline: Boolean,
        val stable: Boolean,
        val sessions: Boolean,
        val borderline: Boolean,
        val confirms: Boolean,
        val plausible: Boolean = false
    ) {
        val matched get() = baseline || stable || sessions
        fun start(available: Boolean) = when {
            matched -> HandwritingSignal.CONSISTENT
            borderline && available -> HandwritingSignal.COLLECTING
            else -> HandwritingSignal.RECHECK
        }

        fun confirmedBy(next: Result?) = borderline && next?.confirms == true
    }

    fun assess(probe: BehaviorSample): Result? {
        if (hasFourth && fingerprintBehaviorSample(probe) == keys.last()) return null
        val baseline = when (original.observe(probe.strokePoints, HandwritingTool.STYLUS)) {
            HandwritingSignal.CONSISTENT -> true
            HandwritingSignal.RECHECK -> false
            else -> return null
        }
        val target = FixedWordMotion.from(probe)
            ?: return Result(baseline, false, false, false, false)
        val shapes = BehaviorScorer.signatureScores(references, probe)
        if (baseline) {
            // A second word must match independently. The same two original references
            // must also support the full timed strokes, including their pauses.
            val style = WordWindow().apply { add(probe) }.finish()
            val confirms = (0 until BehaviorMatcher.REQUIRED).count { i ->
                shapes[i] >= 0.84f &&
                    handwritingDistance(style, WordWindow().apply { add(references[i]) }.finish()) <= 1.0 &&
                    motions[i]?.compare(target, shapes[i], weights)?.supports() == true
            } >= 2
            return Result(true, false, false, false, confirms)
        }
        val costs = motions.mapIndexed { i, ref -> ref?.compare(target, shapes[i]) }
        val stable = weights != null && (0 until BehaviorMatcher.REQUIRED).count { i ->
            val cost = costs[i] ?: return@count false
            cost.near() &&
                motions[i]?.compare(target, shapes[i], weights)?.supports() == true
        } >= 2
        // At least one strict vote and an independent near vote from a different trusted day.
        val sessions = split > 0 && costs.indices.any { i ->
            costs[i]?.supports() == true && costs.indices.any partner@{ j ->
                val other = costs[j] ?: return@partner false
                (i < split) != (j < split) && other.near()
            }
        }
        val borderline = costs.take(BehaviorMatcher.REQUIRED).count { cost ->
            cost != null && cost.base + cost.velocity <= 0.31 && cost.total <= 0.35
        } >= 2
        // Merely allows gathering more evidence. This word contributes no positive vote.
        val plausible = borderline || costs.take(BehaviorMatcher.REQUIRED).count { cost ->
            cost != null && cost.base + cost.velocity <= 0.40 && cost.total <= 0.45
        } >= 2
        return Result(false, stable, sessions, borderline, false, plausible)
    }

    override fun close() = original.close()

    private fun FixedWordMotion.Cost.near() = base + velocity <= 0.24 && total <= 0.27

    companion object {
        fun create(
            initial: List<List<BehaviorPoint>>,
            later: List<List<BehaviorPoint>>
        ): FixedWordEvidence? {
            if (later.isEmpty()) {
                if (initial.size != BehaviorMatcher.REQUIRED) return null
            } else if (initial.size !in 1..2 || later.size !in 1..2 ||
                initial.size + later.size < BehaviorMatcher.REQUIRED
            ) return null
            val samples = (initial + later).map { HandwritingProfile.capture(it) ?: return null }
            if (!BehaviorMatcher.consistent(samples, BehaviorSource.STYLUS)) return null
            val words = samples.take(BehaviorMatcher.REQUIRED).map { it.strokePoints }
            val ready = HandwritingProfile.adaptive(words) as? FixedWordEnrollment.Ready ?: return null
            return FixedWordEvidence(ready.profile, samples, if (later.isEmpty()) 0 else initial.size)
        }
    }
}
