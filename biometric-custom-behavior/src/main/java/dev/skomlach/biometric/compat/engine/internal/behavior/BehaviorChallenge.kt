package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln

/**
 * Opt-in, in-memory evidence for an independently authenticated owner. Bind to one device,
 * input channel and public prompt. The host owns capture integrity, consent and account checks.
 * Call off the UI thread. Close on interruption, a change of owner or withdrawal of consent.
 * This is separate from persisted Behavior credentials and cannot authorize a prompt.
 */
class BehaviorChallenge private constructor(
    private val channel: BehaviorChannel,
    private val source: BehaviorSource,
    private val prompt: String?,
    private val models: BehaviorModelRegistry = BehaviorModels.registry
) : AutoCloseable {
    private val references = mutableListOf<BehaviorSample>()
    private val dynamics = mutableListOf<SignatureDynamics>()
    private var detector: SignatureImitationDetector? = null
    private var finger: FingerVisits? = null
    private var fingerWriting = false
    private var pendingFinger: Assessment? = null

    private val seen = mutableSetOf<Long>()
    private var policy: String? = null
    private var verifying = false
    private var closed = false
    private var busy = false
    private var probes = 0

    /**
     * Enrollment-only repeatability for [enrollFingerWriting]. Unavailable during
     * confirmation, on a bound model, on other challenges or after close. Never a match.
     */
    val fingerSuitability: FingerProfileSuitability?
        @Synchronized get() = finger?.takeUnless { it.pending }?.suitability

    /** Research diagnostic only. A suggestion never overrides a miss or a model veto. */
    var recoverySuggested: Boolean = false
        @Synchronized get
        private set

    /** Last unbound signature only. LOW cannot authorize or establish authenticity. */
    var imitationRisk: BehaviorRiskLevel? = null
        @Synchronized get
        private set

    /** Two-visit contact evidence, absent before a second trusted visit or on an unmeasured
     * or model-bound profile. Never authorizes a match. */
    var fingerRisk: BehaviorRiskLevel? = null
        @Synchronized get
        private set

    /** One more independent capture of the same public mark can complete the pair. */
    val awaitingFingerConfirmation: Boolean
        @Synchronized get() = pendingFinger != null

    /** Advisory only, cleared by the next observation. Never overrides the returned verdict. */
    var fingerSequenceRecoverySuggested: Boolean = false
        @Synchronized get
        private set

    /** Single-probe comparison with enrollment-derived weights. Research diagnostic only. */
    var personalFingerRecoverySuggested: Boolean = false
        @Synchronized get
        private set

    companion object {
        private const val MAX_REFERENCES = 12
        private const val MAX_PROBES = 64

        /** Three consistent, independently trusted signatures. Never use verification attempts. */
        @JvmStatic
        fun enrollSignature(tool: HandwritingTool, samples: List<List<BehaviorPoint>>): BehaviorChallenge? =
            enrollSignature(tool, samples, BehaviorModels.registry)

        /**
         * Three independently trusted examples of the same public mark or word, from one
         * authenticated owner. Pass a dedicated opaque token. Keep device, prompt and tool
         * fixed. A host must close the profile on consent withdrawal or context change.
         */
        @JvmStatic
        fun enrollFingerWriting(ownerToken: Any, samples: List<List<BehaviorPoint>>): BehaviorChallenge? =
            enrollFingerWriting(ownerToken, samples, BehaviorModels.registry)

        @JvmSynthetic
        internal fun enrollFingerWriting(
            ownerToken: Any, samples: List<List<BehaviorPoint>>, models: BehaviorModelRegistry
        ): BehaviorChallenge? {
            val profile = enrollSignature(HandwritingTool.FINGER, samples, models) ?: return null
            val keys = profile.references.map(::fingerprintFingerPath)
            if (keys.distinct().size != keys.size) {
                profile.close()
                return null
            }
            profile.fingerWriting = true
            profile.seen.clear()
            profile.seen.addAll(keys)
            if (profile.policy == null) {
                val contacts = profile.dynamics.zip(profile.references) { trace, sample -> trace.fingerContact(sample) }
                val suitability = if (profile.detector?.hasReferenceMotion == true)
                    assessReferences(profile.references) else FingerProfileSuitability.INSUFFICIENT_DATA
                profile.finger = FingerVisits(ownerToken, contacts, suitability)
            }
            return profile
        }

        private fun assessReferences(refs: List<BehaviorSample>): FingerProfileSuitability {
            val motion = refs.map {
                SignatureMotion.from(it.strokePoints) ?: return FingerProfileSuitability.INSUFFICIENT_DATA
            }
            // Compare distinct captures only. Two agreeing pairs in a triple cover all
            // three samples. Form, tempo and motion must agree on the same pair.
            var support = 0
            for (i in 1 until refs.size) {
                val shape = BehaviorScorer.signatureScores(refs.take(i), refs[i])
                for (j in 0 until i) {
                    val tempo = abs(ln(motion[i].durationMs / motion[j].durationMs))
                    if (shape[j] >= BehaviorSignatureMatcher.MIN_SCORE &&
                        tempo <= BehaviorSignatureMatcher.DURATION_SCALE &&
                        motion[i].distanceTo(motion[j]) <= BehaviorSignatureMatcher.MOTION_SCALE
                    ) support++
                }
            }
            return if (support >= 2) FingerProfileSuitability.REPEATABLE else FingerProfileSuitability.UNSTABLE
        }

        internal fun enrollSignature(
            tool: HandwritingTool, samples: List<List<BehaviorPoint>>, models: BehaviorModelRegistry
        ): BehaviorChallenge? {
            val channel = if (tool == HandwritingTool.STYLUS) BehaviorChannel.STYLUS else BehaviorChannel.FINGER
            val source = if (tool == HandwritingTool.STYLUS) BehaviorSource.STYLUS else BehaviorSource.FINGER
            if (samples.size != BehaviorMatcher.REQUIRED) return null
            val profile = BehaviorChallenge(channel, source, null, models)
            val refs = samples.map { HandwritingProfile.capture(it) ?: return null }
            if (!BehaviorMatcher.consistent(refs, source)) return null
            profile.setReferences(refs)
            return profile
        }

        /** Use a non-secret public phrase of 25–40 characters, one measured key per character. */
        @JvmStatic
        fun enrollPhrase(
            prompt: String, channel: BehaviorChannel, samples: List<BehaviorSample>
        ): BehaviorChallenge? {
            val source = when (channel) {
                BehaviorChannel.HARDWARE_KEYS -> BehaviorSource.HARDWARE
                BehaviorChannel.TOUCH_KEYS -> BehaviorSource.KEYS
                else -> return null
            }
            if (prompt.length !in 25..40 || prompt.trim() != prompt || prompt.isBlank() ||
                prompt.any { it.isISOControl() || it.isSurrogate() } || samples.size != BehaviorMatcher.REQUIRED
            ) return null
            val profile = BehaviorChallenge(channel, source, prompt)
            val refs = samples.map { profile.capture(it) ?: return null }
            if (!BehaviorMatcher.consistent(refs, source)) return null
            profile.setReferences(refs)
            return profile
        }
    }

    private fun setReferences(refs: List<BehaviorSample>) {
        references.addAll(refs)
        refs.mapTo(seen, ::fingerprintBehaviorSample)
        if (prompt == null) refs.mapTo(dynamics, ::SignatureDynamics)
        policy = models.policy(source, refs.first())
        if (prompt == null && policy == null)
            detector = SignatureImitationDetector(refs.map { it.strokePoints })
    }

    /**
     * Explicit enrollment only, after fresh primary authentication of the same owner.
     * Submit each trusted session as a batch. Reject the whole batch on any error.
     * The original anchors never move. The first verification seals enrollment.
     */
    @Synchronized
    fun addTrustedSession(tool: HandwritingTool, samples: List<List<BehaviorPoint>>): Boolean {
        if (closed || verifying || fingerWriting || prompt != null || policy != null ||
            (tool == HandwritingTool.STYLUS) != (channel == BehaviorChannel.STYLUS) ||
            samples.size !in 1..(MAX_REFERENCES - dynamics.size)
        ) return false
        val additions = samples.map { HandwritingProfile.capture(it) ?: return false }
        val visit = prepareVisit(additions) ?: return false
        dynamics.addAll(visit.features)
        seen.addAll(visit.keys)
        return true
    }

    /**
     * Add a whole visit before verification. Use increasing positive serials. The host
     * consumes a fresh primary grant specific to this owner, capture and enrollment purpose.
     * Failed confirmation spends its serial. A closing or verifying profile cannot be updated.
     */
    fun addTrustedFingerSession(
        ownerToken: Any, serial: Long, samples: List<List<BehaviorPoint>>, consumeConfirmation: () -> Boolean
    ): Boolean {
        val pending = synchronized(this) {
            val visits = finger ?: return false
            if (verifying || visits.owner !== ownerToken || visits.pending || serial <= visits.serial ||
                visits.sessions.size >= 3 || samples.size != BehaviorMatcher.REQUIRED) return false
            if (visits.sessions.first().any { it == null }) return false
            val batch = samples.map { HandwritingProfile.capture(it) ?: return false }
            if (!BehaviorMatcher.consistent(batch, source)) return false
            val visit = prepareVisit(batch) ?: return false
            val contacts = visit.features.zip(batch) { trace, sample -> trace.fingerContact(sample) ?: return false }
            // Test the new visit against the frozen first visit before appending anything.
            // A later batch cannot erase a previous inconsistency.
            val suitability = when {
                visits.suitability != FingerProfileSuitability.REPEATABLE -> visits.suitability
                !SignatureImitationDetector(batch.map { it.strokePoints }).hasReferenceMotion ->
                    FingerProfileSuitability.INSUFFICIENT_DATA
                batch.count { BehaviorMatcher.matches(BehaviorMatcher.score(references, it, source), it, source) } >= 2 ->
                    FingerProfileSuitability.REPEATABLE
                else -> FingerProfileSuitability.UNSTABLE
            }
            visits.serial = serial
            visits.pending = true
            PendingFingerVisit(visit.keys, contacts, suitability)
        }
        try {
            if (!consumeConfirmation()) return false
            return synchronized(this) {
                val visits = finger ?: return false
                if (closed || verifying || visits.owner !== ownerToken || visits.serial != serial) return false
                // Keep ordinary evidence and its three-way verdict frozen at the original visit.
                visits.add(pending)
                seen.addAll(pending.keys)
                true
            }
        } finally {
            synchronized(this) { finger?.pending = false }
        }
    }

    private class Visit(val keys: List<Long>, val features: List<SignatureDynamics>)

    private fun prepareVisit(additions: List<BehaviorSample>): Visit? {
        val keys = additions.map(::replayKey)
        if (keys.any { it in seen } || keys.distinct().size != keys.size ||
            additions.any { !BehaviorMatcher.consistent(references + it, source) }
        ) return null
        val features = additions.map(::SignatureDynamics)
        if (features.any { next -> dynamics.take(BehaviorMatcher.REQUIRED).count { it.cost(next) <= 0.24 } < 2 })
            return null
        return Visit(keys, features)
    }

    private fun replayKey(sample: BehaviorSample) =
        if (fingerWriting) fingerprintFingerPath(sample) else fingerprintBehaviorSample(sample)

    private fun capture(sample: BehaviorSample): BehaviorSample? {
        if (prompt == null) {
            if (sample.mode != BehaviorMode.SIGNATURE || sample.phrase != null ||
                sample.keyDownTimesMs.isNotEmpty() || sample.keyUpTimesMs.isNotEmpty()
            ) return null
            return HandwritingProfile.capture(sample.strokePoints)
        }
        if (sample.mode != BehaviorMode.TYPING || sample.phrase != prompt || sample.strokePoints.isNotEmpty() ||
            sample.keyDownTimesMs.size != prompt.length || sample.keyUpTimesMs.size != prompt.length
        ) return null
        val snapshot = sample.copy(keyDownTimesMs = sample.keyDownTimesMs.toList(),
            keyUpTimesMs = sample.keyUpTimesMs.toList())
        return snapshot.takeIf {
            it.hasValidStructure() && it.hasRequiredDataForMode() &&
                it.qualityIssue(source) == BehaviorQualityIssue.NONE &&
                it.keyUpTimesMs.max() - it.keyDownTimesMs.first() in 1..30_000L
        }
    }

    /** Null terminates the session on invalid input, source change, replay or unavailable model. */
    fun observe(sample: BehaviorSample, channel: BehaviorChannel): BehaviorVerdict? =
        evidence(sample, channel)?.verdict

    /** One atomic snapshot from this attempt, including only measured diagnostics.
     * Call instead of observe, never a second time with the same probe. */
    fun evidence(sample: BehaviorSample, channel: BehaviorChannel): BehaviorEvidence? =
        evaluate(sample, channel, sequence = false)

    /**
     * Opt in to at most two consecutive observations on an enrolled finger profile.
     * Continue only while [awaitingFingerConfirmation]. Close on interruption or owner
     * change. Ordinary observation abandons a pending pair. Model decisions stay final.
     */
    fun observeFingerSequence(sample: BehaviorSample, channel: BehaviorChannel): BehaviorVerdict? =
        evaluate(sample, channel, sequence = true)?.verdict

    private fun evaluate(sample: BehaviorSample, channel: BehaviorChannel, sequence: Boolean): BehaviorEvidence? {
        val probe: BehaviorSample
        val bound: String
        val anchors: List<BehaviorSample>
        synchronized(this) {
            if (closed || busy || this.channel != channel || probes >= MAX_PROBES || sequence && !fingerWriting)
                return unavailable()
            val prior = pendingFinger
            pendingFinger = null
            fingerSequenceRecoverySuggested = false
            personalFingerRecoverySuggested = false
            recoverySuggested = false
            imitationRisk = null
            fingerRisk = null
            probes++
            verifying = true
            probe = capture(sample) ?: return unavailable()
            if (!seen.add(replayKey(probe))) return unavailable()
            val model = policy
            if (model == null) {
                val result = compare(probe)
                imitationRisk = result.imitationRisk
                fingerRisk = result.fingerRisk
                personalFingerRecoverySuggested = result.personalRecovery
                recoverySuggested = !result.legacy && if (fingerWriting)
                    fingerRisk == BehaviorRiskLevel.LOW else result.verdict == BehaviorVerdict.RECOGNIZED
                if (sequence && !result.legacy && !recoverySuggested) {
                    if (prior == null && result.canConfirm && probes < MAX_PROBES) {
                        pendingFinger = result
                        return snapshot(BehaviorVerdict.INSUFFICIENT_DATA)
                    }
                    fingerSequenceRecoverySuggested = prior?.confirmedBy(result) == true
                }
                return snapshot(result.safeVerdict)
            }
            bound = model
            anchors = references.toList()
            busy = true
        }
        // A host classifier can block. Allow consent withdrawal and discard its late answer.
        val verdict = try {
            models.assess(bound, source, anchors, probe)
        } catch (_: IllegalStateException) {
            null
        }
        return synchronized(this) {
            busy = false
            if (closed || verdict == null) unavailable() else snapshot(verdict)
        }
    }

    /** Separate offline trials against a frozen enrollment, without accumulating other actors' probes. */
    @JvmSynthetic
    @Synchronized
    internal fun study(sample: BehaviorSample): Assessment? {
        check(!closed && !verifying && policy == null)
        val probe = capture(sample) ?: return null
        if (replayKey(probe) in seen) return null
        return compare(probe)
    }

    private fun compare(probe: BehaviorSample): Assessment {
        val score = BehaviorMatcher.score(references, probe, source)
        val legacy = BehaviorMatcher.matches(score, probe, source)
        val floor = if (prompt == null) BehaviorSignatureMatcher.MIN_SCORE
            else BehaviorMatcher.typingFloor(prompt.length, false)
        var contact: FingerAssessment? = null
        val ratio = if (prompt == null) {
            val target = SignatureDynamics(probe)
            contact = finger?.compare(target.fingerContact(probe))
            val costs = dynamics.map { it.cost(target) }
            // Require independent support, including at least one original reference.
            val cost = maxOf(costs.sorted()[1], costs.take(BehaviorMatcher.REQUIRED).min())
            val limit = if (channel == BehaviorChannel.STYLUS) 0.125 else 0.105
            cost / limit
        } else {
            val input = BehaviorMatcher.timingFeatures(probe, false)
            val refs = references.map { BehaviorMatcher.timingFeatures(it, false) }
            // A long prompt permits a trimmed error, with separate dwell and interval guards.
            fun error(indices: IntRange): Double {
                val errors = indices.map { i ->
                    val center = refs.map { it[i] }.sorted()[1]
                    abs(input[i] - center)
                }.sorted()
                return errors.take(errors.size - errors.size / 10).average()
            }
            maxOf(error(0 until prompt.length) / 0.16, error(prompt.length until input.size) / 0.21)
        }
        val baseline = score.total.toDouble() / floor
        val combined = maxOf(baseline, 2.0 - ratio)
        return Assessment(legacy, baseline, combined, detector?.assess(probe.strokePoints), contact)
    }

    internal class Assessment(
        val legacy: Boolean, val baseline: Double, val proposed: Double,
        val imitationRisk: BehaviorRiskLevel? = null, val contact: FingerAssessment? = null
    ) {
        private val eligible get() = !legacy && fingerRisk == BehaviorRiskLevel.UNCERTAIN &&
            imitationRisk != null && imitationRisk != BehaviorRiskLevel.ELEVATED

        val canConfirm get() = eligible && contact?.personal?.any { it < FingerAssessment.PAIR_MAX } == true
        val personalRecovery get() = eligible && contact?.personal?.any { it < FingerAssessment.LIMIT } == true

        // Require both probes to agree with the same trusted visit, never two unrelated minima.
        fun confirmedBy(next: Assessment, personalized: Boolean = true): Boolean {
            if (!eligible || !next.eligible) return false
            val a = contact?.costs(personalized) ?: return false
            val b = next.contact?.costs(personalized) ?: return false
            // Two borderline traces can both be practiced copies. Require one strong
            // contact vote or independent low imitation risk on both traces.
            val lowRisk = imitationRisk == BehaviorRiskLevel.LOW && next.imitationRisk == BehaviorRiskLevel.LOW
            return a.size == b.size && a.indices.any { i ->
                (lowRisk || minOf(a[i], b[i]) < FingerAssessment.LIMIT) &&
                    maxOf(a[i], b[i]) < FingerAssessment.PAIR_MAX &&
                    (a[i] + b[i]) / 2 < FingerAssessment.PAIR_MEAN
            }
        }

        val fingerRisk get() = contact?.supported?.let { cost ->
            when {
                cost >= 2 * FingerAssessment.LIMIT -> BehaviorRiskLevel.ELEVATED
                cost < FingerAssessment.LIMIT && imitationRisk != null &&
                    imitationRisk != BehaviorRiskLevel.ELEVATED -> BehaviorRiskLevel.LOW
                else -> BehaviorRiskLevel.UNCERTAIN
            }
        }

        val safeVerdict get() = when {
            legacy -> BehaviorVerdict.RECOGNIZED
            verdict == BehaviorVerdict.REJECTED -> BehaviorVerdict.REJECTED
            else -> BehaviorVerdict.INSUFFICIENT_DATA
        }

        val verdict get() = when {
            proposed >= 1.0 -> BehaviorVerdict.RECOGNIZED
            proposed < 0.8 -> BehaviorVerdict.REJECTED
            else -> BehaviorVerdict.INSUFFICIENT_DATA
        }
    }

    private class PendingFingerVisit(
        val keys: List<Long>, val contacts: List<SignatureDynamics.FingerContact>, val suitability: FingerProfileSuitability
    )

    private class FingerVisits(
        val owner: Any, first: List<SignatureDynamics.FingerContact?>, var suitability: FingerProfileSuitability
    ) {
        val sessions = mutableListOf(first)
        private var stability: SignatureDynamics.Stability? = null
        var serial = 0L
        var pending = false

        fun add(visit: PendingFingerVisit) {
            sessions.add(visit.contacts)
            stability = SignatureDynamics.FingerContact.stability(
                sessions.first().requireNoNulls(), sessions.drop(1).flatten().requireNoNulls())
            suitability = visit.suitability
        }

        fun compare(probe: SignatureDynamics.FingerContact?): FingerAssessment? {
            if (probe == null || sessions.first().any { it == null }) return null
            // A practiced imitation can match an entire visit. Require separate majorities
            // in the original visit and a later trusted visit. Never pool isolated votes.
            val costs = sessions.map { visit -> visit.map { requireNotNull(it).costs(probe, stability) } }
            fun medians(personal: Boolean) = costs.map { visit ->
                visit.map { if (personal) it.personal else it.original }.sorted()[1]
            }
            val ordinary = medians(false)
            fun supported(values: List<Double>) = values.drop(1).map { maxOf(values.first(), it) }
            val pairs = supported(ordinary)
            return FingerAssessment(ordinary.first(), pairs.minOrNull(), pairs, supported(medians(true)))
        }
    }

    internal class FingerAssessment(
        val first: Double, val supported: Double?,
        private val ordinary: List<Double> = emptyList(), val personal: List<Double> = emptyList()
    ) {
        fun costs(personalized: Boolean) = if (personalized) personal else ordinary

        companion object {
            const val LIMIT = 0.25
            const val PAIR_MAX = 0.36
            const val PAIR_MEAN = 0.325
        }
    }

    // Called only under the session lock after capture has passed the channel's quality checks.
    private fun snapshot(verdict: BehaviorVerdict) =
        BehaviorEvidence(verdict, fingerRisk, imitationRisk, fingerSuitability, BehaviorQualityIssue.NONE)

    private fun unavailable(): BehaviorEvidence? {
        close()
        return null
    }

    @Synchronized
    override fun close() {
        closed = true
        detector = null
        finger = null
        pendingFinger = null
        fingerSequenceRecoverySuggested = false
        personalFingerRecoverySuggested = false
        fingerRisk = null
        imitationRisk = null
        recoverySuggested = false
        policy = null
        references.clear()
        dynamics.clear()
        seen.clear()
    }
}
