package dev.skomlach.biometric.compat.engine.internal.behavior

/**
 * Trusted samples of one writer, grouped by an opaque, call-local ordinal.
 * Use a different ordinal for each independent writer. Do not use account identifiers.
 */
class FingerWritingBatch(val writerIndex: Int, val samples: List<List<BehaviorPoint>>) {
    internal companion object {
        val writerCount = 4..64

        inline fun screenGroup(
            group: List<FingerWritingBatch>, count: Int, owner: Int? = null,
            seen: MutableSet<Long> = mutableSetOf(), consume: (List<BehaviorSample>) -> Unit
        ): Boolean {
            if (group.size !in writerCount) return false
            val writers = mutableSetOf<Int>()
            for (writer in group) {
                if (writer.writerIndex == owner || !writers.add(writer.writerIndex)) return false
                consume(writer.screen(count, seen) ?: return false)
            }
            return true
        }
    }
    @JvmSynthetic
    internal fun screen(count: Int, seen: MutableSet<Long>): List<BehaviorSample>? {
        if (samples.size != count) return null
        return samples.map { points ->
            val sample = HandwritingProfile.capture(points) ?: return null
            if (!seen.add(fingerprintFingerPath(sample))) return null
            sample
        }
    }
}

/**
 * Local enrollment diagnostic against a host-supplied comparison group. Never authorizes
 * access, replaces primary authentication or establishes a population false acceptance rate.
 * Use only consented or licensed, comparable finger captures on a worker thread. Keep
 * verification probes out of both inputs. The host owns attribution, sample lifetime and
 * cancellation on withdrawal. Discard the result on any change of owner or capture context.
 */
enum class FingerDistinctiveness {
    INSUFFICIENT_DATA,
    OVERLAP,
    NEAR_MATCH,
    SEPARATED_IN_SAMPLE;

    companion object {
        private val style = HandwritingMode.CONTINUOUS_HANDWRITING
        private val floor = BehaviorSignatureMatcher.MIN_SCORE.toDouble()

        /**
         * Three independent captures per writer. Use the same prompt for a repeated word or
         * glyph, or each writer's own signature for an untargeted signature comparison.
         * Supply 4–64 other writers. A model-bound mark cannot be assessed.
         */
        @JvmStatic
        fun assessMark(owner: FingerWritingBatch, others: List<FingerWritingBatch>): FingerDistinctiveness =
            assessMark(owner, others, BehaviorModels.registry)

        @JvmSynthetic
        internal fun assessMark(
            owner: FingerWritingBatch, others: List<FingerWritingBatch>, models: BehaviorModelRegistry
        ): FingerDistinctiveness {
            val seen = mutableSetOf<Long>()
            val refs = owner.screen(BehaviorMatcher.REQUIRED, seen) ?: return INSUFFICIENT_DATA
            val profile = BehaviorChallenge.enrollFingerWriting(Any(), refs.map { it.strokePoints }, models)
                ?: return INSUFFICIENT_DATA
            profile.use {
                if (it.fingerSuitability == null || it.fingerSuitability == FingerProfileSuitability.INSUFFICIENT_DATA)
                    return INSUFFICIENT_DATA
                return assess(owner, others, BehaviorMatcher.REQUIRED, seen) { batch ->
                    if (!SignatureImitationDetector(batch.map { sample -> sample.strokePoints }).hasReferenceMotion)
                        return@assess INSUFFICIENT_DATA
                    var result = SEPARATED_IN_SAMPLE
                    for (sample in batch) {
                        val comparison = profile.study(sample) ?: return@assess INSUFFICIENT_DATA
                        if (!comparison.baseline.isFinite()) return@assess INSUFFICIENT_DATA
                        if (comparison.legacy) return@assess OVERLAP
                        // Reserve one extra matcher tolerance below the ordinary floor.
                        if (comparison.baseline * floor >= 2 * floor - 1) result = NEAR_MATCH
                    }
                    result
                }
            }
        }

        /**
         * Use 36 segmented words for the owner and 24 per comparison writer (4–64 writers).
         * Run the existing two-window comparison independently for each other writer.
         */
        @JvmStatic
        fun assessStyle(owner: FingerWritingBatch, others: List<FingerWritingBatch>): FingerDistinctiveness {
            val seen = mutableSetOf<Long>()
            val refs = owner.screen(style.enrollmentWords, seen)?.map { it.strokePoints } ?: return INSUFFICIENT_DATA
            return assess(owner, others, 2 * style.windowWords, seen) { batch ->
                val profile = style.enrollWithFingerStyle(refs, HandwritingTool.FINGER) ?: return@assess INSUFFICIENT_DATA
                profile.use {
                    if (it.fingerSuitability == null || it.fingerSuitability == FingerProfileSuitability.INSUFFICIENT_DATA)
                        return@assess INSUFFICIENT_DATA
                    for (window in batch.chunked(style.windowWords)) {
                        val motion = StrokeDynamics()
                        window.forEach { sample -> motion.add(sample.strokePoints) }
                        if (motion.features() == null) return@assess INSUFFICIENT_DATA
                    }
                    for (sample in batch) {
                        when (it.observe(sample.strokePoints, HandwritingTool.FINGER)) {
                            HandwritingSignal.UNAVAILABLE -> return@assess INSUFFICIENT_DATA
                            HandwritingSignal.CONSISTENT -> return@assess OVERLAP
                            HandwritingSignal.RECHECK -> return@assess if (it.fingerStyleRecoverySuggested)
                                NEAR_MATCH else SEPARATED_IN_SAMPLE
                            HandwritingSignal.COLLECTING -> Unit
                        }
                    }
                    INSUFFICIENT_DATA
                }
            }
        }

        private inline fun assess(
            owner: FingerWritingBatch, others: List<FingerWritingBatch>, count: Int,
            seen: MutableSet<Long>, compare: (List<BehaviorSample>) -> FingerDistinctiveness
        ): FingerDistinctiveness {
            var result = SEPARATED_IN_SAMPLE
            val valid = FingerWritingBatch.screenGroup(others, count, owner.writerIndex, seen) { batch ->
                when (compare(batch)) {
                    INSUFFICIENT_DATA -> return INSUFFICIENT_DATA
                    OVERLAP -> result = OVERLAP
                    NEAR_MATCH -> if (result != OVERLAP) result = NEAR_MATCH
                    SEPARATED_IN_SAMPLE -> Unit
                }
            }
            return if (valid) result else INSUFFICIENT_DATA
        }
    }
}
