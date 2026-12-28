package dev.skomlach.biometric.compat.engine.internal.behavior

private class Decisions {
    val probes = mutableMapOf<Pair<Int, Int>, FixedWordEvidence.Result>()
    val imitations = mutableListOf<FixedWordEvidence.Result>()
}

fun main(args: Array<String>) {
    val paired = args.single() == "words"
    val groups = readHandwriting().toSortedMap()
    check(!paired || (groups.size >= 5 && groups.keys.toList() == (0 until groups.size).toList()))
    val profiles = mutableMapOf<Pair<Int, Int>, Decisions>()
    var fourth = 0
    var skipped = 0
    for ((prompt, writers) in groups) {
        for ((owner, data) in writers) {
            val first = data.enrollment.take(BehaviorMatcher.REQUIRED).map { it.strokePoints }
            val later = data.laterEnrollment.map { it.strokePoints }
            check(paired == later.isNotEmpty())
            val refs = (data.enrollment + data.laterEnrollment).take(BehaviorMatcher.REQUIRED)
            val profile = FixedWordEvidence.create(first, later) ?: run {
                if (later.size + first.size == 4) FixedWordEvidence.create(first, later.take(1)) else null
            }
            if (profile == null) {
                check(HandwritingMode.HANDWRITING.enroll(refs.map { it.strokePoints }, HandwritingTool.STYLUS) == null)
                skipped++
                continue
            }
            if (profile.hasFourth) fourth++
            val decisions = Decisions()
            profiles[prompt to owner] = decisions
            profile.use {
                fun decision(probe: BehaviorSample): FixedWordEvidence.Result? {
                    if (!probe.usable(BehaviorSource.STYLUS) ||
                        probe.strokePoints.last().timestampMs - probe.strokePoints.first().timestampMs !in 1L..30_000L
                    ) return null
                    val result = checkNotNull(it.assess(probe))
                    if (!result.baseline && (result.matched || result.plausible)) {
                        val bound = BehaviorMatcher.score(refs, probe, BehaviorSource.STYLUS, modelBound = true)
                        check(!BehaviorMatcher.matches(bound, probe, BehaviorSource.STYLUS))
                    }
                    return result
                }
                for ((actor, attempts) in writers) for ((index, probe) in attempts.probes.withIndex()) {
                    decisions.probes[actor to index] = decision(probe) ?: continue
                }
                data.imitations.mapNotNullTo(decisions.imitations, ::decision)
            }
        }
    }
    println("enrolled ${profiles.size} skipped $skipped fourth $fourth")
    for ((identity, decisions) in profiles) {
        val (prompt, owner) = identity
        // Enrollment alone fixes the available prefix. A missing probe ends the attempt.
        fun chain(direction: Int) = if (!paired) emptyList() else (1..4).map { step ->
            profiles[(prompt + direction * step + groups.size) % groups.size to owner]
        }.takeWhile { it != null }.filterNotNull()
        val next = chain(1)
        val previous = chain(-1)
        fun row(kind: Char, first: FixedWordEvidence.Result, key: Pair<Int, Int>?) {
            val second = next.firstOrNull()?.probes?.get(key)
            val shifted = previous.firstOrNull()?.probes?.get(key)
            fun accepts(next: FixedWordEvidence.Result?) = when (first.start(next != null)) {
                HandwritingSignal.CONSISTENT -> true
                HandwritingSignal.COLLECTING -> first.confirmedBy(next)
                HandwritingSignal.RECHECK -> false
                HandwritingSignal.UNAVAILABLE -> error("Invalid probe")
            }
            val flags = listOf(first.baseline, first.stable, first.sessions, first.borderline,
                second != null, first.confirmedBy(second), first.confirmedBy(shifted), accepts(second), accepts(shifted))
            fun run(chain: List<Decisions>, budget: Int): Int {
                val progress = WordProgress(minOf(budget, 1 + chain.size))
                var signal = progress.add(first)
                while (signal == HandwritingSignal.COLLECTING) {
                    val probe = chain[progress.used - 1].probes[key] ?: return -progress.used
                    signal = progress.add(probe)
                }
                return if (signal == HandwritingSignal.CONSISTENT) progress.used else -progress.used
            }
            val outcomes = listOf(next, previous).flatMap { order -> (3..5).map { run(order, it) } }
            val bits = flags.joinToString("") { if (it) "1" else "0" }
            println("$prompt $owner $kind $bits " + outcomes.joinToString(","))
        }
        for ((key, first) in decisions.probes) {
            row(if (key.first == owner) 'g' else 'r', first, key)
        }
        for (result in decisions.imitations) row('f', result, null)
    }
    println("end")
}
