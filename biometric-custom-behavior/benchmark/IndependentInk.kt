package dev.skomlach.biometric.compat.engine.internal.behavior

// Local subprocess protocol. The parent resolves these indices in the same
// capture table for the external classifiers. No coordinates leave this process.
fun main() {
    val source = BehaviorSource.STYLUS
    val tool = HandwritingTool.STYLUS
    val mode = HandwritingMode.HANDWRITING
    val groups = readHandwriting()
    for ((prompt, writers) in groups) {
        fun usable(sample: BehaviorSample) = sample.usable(source) &&
            sample.strokePoints.last().timestampMs - sample.strokePoints.first().timestampMs in 1L..30_000L
        val probes = writers.mapValues { (_, data) ->
            data.probes.withIndex().filter { usable(it.value) }
        }
        for ((owner, data) in writers) {
            val refs = data.enrollment.take(mode.enrollmentWords)
            val words = refs.map { it.strokePoints }
            val existing = mode.enroll(words, tool)
            var enhanced = mode.enrollAdaptive(words, tool)
            check((existing != null) == (enhanced is FixedWordEnrollment.Ready))
            val requested = enhanced == FixedWordEnrollment.NeedsSample
            if (requested && data.enrollment.size == words.size + 1) {
                enhanced = mode.enrollAdaptive(data.enrollment.map { it.strokePoints }, tool)
            }
            if (enhanced !is FixedWordEnrollment.Ready) {
                println("skip $prompt $owner $requested")
                continue
            }
            println("profile $prompt $owner $requested")
            fun trial(actor: Int, index: Int, sample: BehaviorSample, imitation: Boolean) {
                fun accepted(profile: HandwritingProfile): Boolean = when (profile.observe(sample.strokePoints, tool)) {
                    HandwritingSignal.CONSISTENT -> true
                    HandwritingSignal.RECHECK -> false
                    else -> error("Unexpected capture state")
                }
                val before = existing != null && accepted(existing)
                val after = accepted(enhanced.profile)
                if (existing != null && after && !before) {
                    val bound = BehaviorMatcher.score(refs, sample, source, modelBound = true)
                    check(!BehaviorMatcher.matches(bound, sample, source))
                }
                val kind = if (imitation) "f" else if (owner == actor) "g" else "r"
                println("$kind $actor $index ${if (before) 1 else 0} ${if (after) 1 else 0}")
            }
            for ((actor, attempts) in probes) {
                for ((index, probe) in attempts) trial(actor, index, probe, false)
            }
            for ((index, imitation) in data.imitations.withIndex()) {
                if (usable(imitation)) trial(owner, index, imitation, true)
            }
            existing?.close()
            enhanced.profile.close()
        }
    }
    println("end")
}
