package dev.skomlach.biometric.compat.engine.internal.behavior

import java.util.Locale

private val mode = HandwritingMode.HANDWRITING
private val tool = HandwritingTool.STYLUS
private val source = BehaviorSource.STYLUS

private class Results {
    var genuine = 0
    var random = 0
    var trueMatches = 0
    var falseMatches = 0
    var improved = 0
    var regressed = 0
    var higherFar = 0

    fun report(name: String) {
        println("$name genuine $trueMatches/$genuine, random $falseMatches/$random, " +
            "profiles with more genuine matches $improved, worse $regressed, higher FAR $higherFar")
    }
}

private class Development {
    private val genuine = mutableListOf<Double>()
    private val impostors = mutableListOf<Double>()

    fun add(own: Boolean, cost: Double) {
        (if (own) genuine else impostors) += cost
    }

    fun report(name: String) {
        for ((label, costs) in listOf("genuine" to genuine, "random" to impostors)) {
            if (costs.isEmpty()) continue
            costs.sort()
            println("$name $label ${costs.size}, quantiles 0/1/5/10/25/50/100 " +
                listOf(0, 1, 5, 10, 25, 50, 100).joinToString(" ") {
                    "%.4f".format(Locale.ROOT, costs[it * costs.lastIndex / 100])
                })
        }
    }
}

fun main(args: Array<String>) {
    val development = args.single() == "fixed-development"
    val groups = readHandwriting()
    check(groups.size == (if (development) 30 else 180))
    var enrolled = 0
    var requested = 0
    var available = 0
    var recovered = 0
    val old = Results()
    val adaptive = Results()
    val extra = Results()
    val velocities = Development()
    val pauses = Development()
    val both = Development()
    for (subjects in groups.values) {
        check(subjects.size == 24)
        check(subjects.values.count { it.enrollment.size == 4 } == 16)
        check(subjects.values.all { it.enrollment.size in 3..4 && it.probes.size in 1..2 })
        val probes = subjects.mapValues { (_, data) -> data.probes.filter { it.usable(source) } }
        for ((owner, data) in subjects) {
            val refs = data.enrollment.take(mode.enrollmentWords)
            val words = refs.map { it.strokePoints }
            val original = mode.enroll(words, tool)
            var result = mode.enrollAdaptive(words, tool)
            check((original != null) == (result is FixedWordEnrollment.Ready))
            if (original != null) enrolled++
            if (result == FixedWordEnrollment.NeedsSample) {
                requested++
                if (data.enrollment.size > words.size) {
                    available++
                    result = mode.enrollAdaptive(data.enrollment.map { it.strokePoints }, tool)
                    check(result != FixedWordEnrollment.NeedsSample)
                }
            }
            if (result !is FixedWordEnrollment.Ready) continue
            if (original == null) recovered++
            val stats = if (original == null) extra else adaptive
            var genuineDelta = 0
            var randomDelta = 0
            for ((actor, attempts) in probes) for (probe in attempts) {
                val own = owner == actor
                fun accepts(profile: HandwritingProfile, counts: Results): Boolean {
                    val signal = profile.observe(probe.strokePoints, tool)
                    check(signal == HandwritingSignal.CONSISTENT || signal == HandwritingSignal.RECHECK)
                    val match = signal == HandwritingSignal.CONSISTENT
                    if (own) {
                        counts.genuine++
                        if (match) counts.trueMatches++
                    } else {
                        counts.random++
                        if (match) counts.falseMatches++
                    }
                    return match
                }
                val before = original != null && accepts(original, old)
                val after = accepts(result.profile, stats)
                if (original != null && !before && after) {
                    // Supplemental matches must never promote a rejected model-bound signature.
                    val score = BehaviorMatcher.score(refs, probe, source, modelBound = true)
                    check(!BehaviorMatcher.matches(score, probe, source))
                }
                if (before != after) {
                    val delta = if (after) 1 else -1
                    if (own) genuineDelta += delta else randomDelta += delta
                }
                if (development && original != null && !before) {
                    val motion = FixedWordMotion.from(probe) ?: continue
                    val shapes = BehaviorScorer.signatureScores(refs, probe)
                    val costs = refs.mapIndexedNotNull { i, ref ->
                        FixedWordMotion.from(ref)?.compare(motion, shapes[i])
                    }
                    if (costs.size >= 2) {
                        velocities.add(own, costs.map { it.base + it.velocity }.sorted()[1])
                        pauses.add(own, costs.map { it.base + it.pause }.sorted()[1])
                        both.add(own, costs.map { it.total }.sorted()[1])
                    }
                }
            }
            if (genuineDelta > 0) stats.improved++
            if (genuineDelta < 0) stats.regressed++
            if (randomDelta > 0) stats.higherFar++
            original?.close()
            result.profile.close()
        }
    }
    println("Fixed enrolled $enrolled/${groups.size * 24}, requested $requested, available $available, recovered $recovered")
    old.report("Original")
    adaptive.report("Adaptive")
    extra.report("Recovered")
    if (development) {
        check(enrolled == 566 && old.genuine == 746 && old.random == 16800)
        check(old.trueMatches == 305 && old.falseMatches == 56)
        velocities.report("Velocity")
        pauses.report("Pauses")
        both.report("Combined")
    }
    check(old.genuine > 0 && old.random > 0 && old.genuine == adaptive.genuine && old.random == adaptive.random)
    check(adaptive.regressed == 0 && adaptive.higherFar == 0 && extra.higherFar == 0)
}
