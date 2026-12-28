package dev.skomlach.biometric.compat.engine.internal.behavior

/** A single advisory result. Never an authentication credential. Unmeasured fields stay absent. */
class BehaviorEvidence internal constructor(
    val verdict: BehaviorVerdict,
    val risk: BehaviorRiskLevel? = null,
    val imitationRisk: BehaviorRiskLevel? = null,
    val suitability: FingerProfileSuitability? = null,
    val quality: BehaviorQualityIssue? = null
) {
    /** Only categorical results may cross an optional Flutter or React Native bridge. */
    fun toPayload(): Map<String, String> = buildMap {
        put("verdict", verdict.name)
        risk?.let { put("risk", it.name) }
        imitationRisk?.let { put("imitationRisk", it.name) }
        suitability?.let { put("suitability", it.name) }
        quality?.let { put("quality", it.name) }
    }
}

/**
 * One continuous stream for one authenticated owner. Pass every signal in order, including
 * startup and failures. A single mismatch requests more evidence. A second consecutive
 * mismatch requests primary authentication. Never reuse across sessions or on loss of consent.
 * Null means the stream is unavailable and must be discarded.
 */
class BehaviorRiskSession : AutoCloseable {
    private enum class Stream { TYPING, WRITING }
    private var stream: Stream? = null
    private var pending = false
    private var closed = false

    /** Feed each signal once. Supply personalRisk from the same synchronous callback only. */
    fun evidence(signal: ContinuousTypingSignal, personalRisk: BehaviorRiskLevel? = null): BehaviorEvidence? =
        observe(signal)?.let {
            val measured = signal == ContinuousTypingSignal.RECHECK || signal == ContinuousTypingSignal.CONSISTENT
            BehaviorEvidence(it, risk = if (measured) personalRisk else null)
        }

    fun evidence(signal: HandwritingSignal): BehaviorEvidence? =
        observe(signal)?.let { BehaviorEvidence(it) }

    @Synchronized
    fun observe(signal: ContinuousTypingSignal): BehaviorVerdict? {
        if (signal == ContinuousTypingSignal.UNAVAILABLE ||
            stream != null && signal == ContinuousTypingSignal.READY
        ) return unavailable()
        return update(Stream.TYPING, when (signal) {
            ContinuousTypingSignal.CONSISTENT -> true
            ContinuousTypingSignal.RECHECK -> false
            else -> null
        })
    }

    @Synchronized
    fun observe(signal: HandwritingSignal): BehaviorVerdict? {
        if (signal == HandwritingSignal.UNAVAILABLE) return unavailable()
        return update(Stream.WRITING, when (signal) {
            HandwritingSignal.CONSISTENT -> true
            HandwritingSignal.RECHECK -> false
            else -> null
        })
    }

    private fun update(input: Stream, match: Boolean?): BehaviorVerdict? {
        if (closed || stream != null && stream != input) return unavailable()
        stream = input
        if (match == null) return BehaviorVerdict.INSUFFICIENT_DATA
        if (!match && pending) {
            close()
            return BehaviorVerdict.REJECTED
        }
        pending = !match
        return if (match) BehaviorVerdict.RECOGNIZED else BehaviorVerdict.INSUFFICIENT_DATA
    }

    private fun unavailable(): BehaviorVerdict? {
        close()
        return null
    }

    @Synchronized
    override fun close() {
        closed = true
        stream = null
        pending = false
    }
}
