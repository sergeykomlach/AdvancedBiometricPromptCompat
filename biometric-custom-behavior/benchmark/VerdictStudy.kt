package dev.skomlach.biometric.compat.engine.internal.behavior

/** Local, anonymous pipe. The Python parent publishes only aggregates. */
internal fun report(
    owner: Int, kind: String, old: Boolean, verdict: BehaviorVerdict?, a: Double, b: Double,
    risk: BehaviorRiskLevel? = null, flat: Boolean = false
) {
    val code = when (verdict) {
        BehaviorVerdict.RECOGNIZED -> "M"
        BehaviorVerdict.INSUFFICIENT_DATA -> "U"
        BehaviorVerdict.REJECTED -> "R"
        null -> "X"
    }
    val diagnostic = if (risk == null) "" else " $risk ${if (flat) 1 else 0}"
    println("$owner $kind ${if (old) 1 else 0} $code $a $b$diagnostic")
}

private fun challenge(
    subjects: Map<Int, Captures>, source: BehaviorSource, rolling: Boolean, offset: Int, risk: Boolean = false
) {
    val typing = source == BehaviorSource.HARDWARE
    val tool = if (source == BehaviorSource.FINGER) HandwritingTool.FINGER else HandwritingTool.STYLUS
    for ((owner, data) in subjects) {
        val id = offset + owner
        val refs = if (rolling) data.references(source) else data.enrollment.take(BehaviorMatcher.REQUIRED)
        val profile = if (typing)
            BehaviorChallenge.enrollPhrase("x".repeat(30), BehaviorChannel.HARDWARE_KEYS, refs)
        else BehaviorChallenge.enrollSignature(tool, refs.map { it.strokePoints })
        if (profile == null) {
            println("skip $id")
            continue
        }
        val added = if (data.laterEnrollment.isNotEmpty()) profile.addTrustedSession(
            tool, data.laterEnrollment.map { it.strokePoints }
        ) else false
        println("enrolled $id ${if (added) 1 else 0}")
        profile.use {
            fun trial(kind: String, probe: BehaviorSample) {
                val result = profile.study(probe) ?: return report(id, kind, false, null, 0.0, 0.0)
                report(id, kind, result.legacy, result.verdict, result.baseline, result.proposed,
                    if (risk) checkNotNull(result.imitationRisk) else null)
            }
            for ((actor, captures) in subjects) {
                for (probe in captures.probes) trial(if (owner == actor) "g" else "r", probe)
            }
            for (probe in data.imitations) trial("i", probe)
        }
    }
}

private fun phrases(touch: Boolean) {
    val subjects = mutableMapOf<Int, Captures>()
    System.`in`.bufferedReader().forEachLine { line ->
        val row = line.split(' ')
        val length = if (touch) 25 else 30
        require(row.size == length * 2 + 2 && row[1] in listOf("ref", "probe"))
        val data = subjects.getOrPut(row.first().toInt()) { Captures() }
        val sample = BehaviorSample(BehaviorMode.TYPING, "x".repeat(length),
            row.subList(2, length + 2).map(String::toLong), row.drop(length + 2).map(String::toLong), emptyList())
        if (row[1] == "ref") data.enrollment += sample else data.probes += sample
    }
    if (!touch) return challenge(subjects, BehaviorSource.HARDWARE, false, 0)
    fun prefix(sample: BehaviorSample) = sample.copy(phrase = "x".repeat(10),
        keyDownTimesMs = sample.keyDownTimesMs.take(10), keyUpTimesMs = sample.keyUpTimesMs.take(10))
    val source = BehaviorSource.KEYS
    for ((owner, data) in subjects) {
        val refs = data.enrollment.map(::prefix)
        val profile = BehaviorChallenge.enrollPhrase("x".repeat(25), BehaviorChannel.TOUCH_KEYS, data.enrollment)
        if (profile == null || !refs.all { it.usable(source) } || !BehaviorMatcher.consistent(refs, source)) {
            profile?.close()
            println("skip $owner")
            continue
        }
        println("enrolled $owner 0")
        profile.use {
            for ((actor, writer) in subjects) for (probe in writer.probes) {
                val kind = if (actor == owner) "g" else "r"
                val first = prefix(probe)
                val result = profile.study(probe)
                if (!first.usable(source) || refs.any { BehaviorMatcher.duplicates(it, first, source) } || result == null) {
                    report(owner, kind, false, null, 0.0, 0.0)
                    continue
                }
                val old = BehaviorMatcher.score(refs, first, source)
                report(owner, kind, BehaviorMatcher.matches(old, first, source), result.safeVerdict,
                    old.total.toDouble(), result.baseline)
            }
        }
    }
}

internal fun readTypingWindows(lastVisit: Int, consume: (Int, Int, DoubleArray?) -> Unit) {
    var excluded = 0
    System.`in`.bufferedReader().forEachLine { line ->
        val row = line.split(' ')
        val n = ContinuousTypingProfile.KEYS
        require(row.size == 2 + 2 * n)
        val visit = row[1].toInt()
        require(visit in 1..lastVisit)
        val window = ContinuousTypingProfile.features(
            LongArray(n) { row[it + 2].toLong() }, LongArray(n) { row[it + n + 2].toLong() })
        if (window == null) excluded++
        consume(row.first().toInt(), visit, window)
    }
    println("excluded $excluded")
}

private fun continuous(corpus: String, personal: Boolean, wide: Boolean) {
    val shifted = corpus.endsWith("shifted")
    val pooled = '-' in corpus
    val sliding = corpus.startsWith("slide-")
    val limit = when {
        corpus == "single" -> 1
        sliding || corpus.startsWith("long-") -> 4
        else -> 2
    }
    var closest = Double.POSITIVE_INFINITY
    var closestNew = Double.POSITIVE_INFINITY
    val subjects = mutableMapOf<Int, Pair<MutableList<DoubleArray>, MutableList<DoubleArray>>>()
    readTypingWindows(2) { owner, visit, window ->
        if (window == null) return@readTypingWindows
        val data = subjects.getOrPut(owner) { mutableListOf<DoubleArray>() to mutableListOf() }
        (if (visit == 1) data.first else data.second).add(window)
    }
    for ((owner, data) in subjects) {
        val base = data.first.take(ContinuousTypingProfile.ENROLL)
        if (base.size != ContinuousTypingProfile.ENROLL) {
            println("skip $owner")
            continue
        }
        println("enrolled $owner 0")
        val reference = DoubleArray(base.first().size) { i -> base.sumOf { it[i] / base.size } }
        val calibrated = if (personal) PersonalTypingRisk(base, reference) else null
        val group = ContinuousTypingProfile.VERIFY
        for ((actor, other) in subjects) {
            val probes = other.second.windowed(group, group).map { part ->
                DoubleArray(reference.size) { i -> part.sumOf { it[i] / group } }
            }
            val stride = if (shifted) 1 else limit
            for ((index, attempt) in probes.windowed(limit, stride, partialWindows = true).withIndex()) {
                val risk = BehaviorRiskSession()
                var best = Double.NEGATIVE_INFINITY
                var recognized = false
                var result: BehaviorVerdict? = null
                var level = BehaviorRiskLevel.ELEVATED
                var flat = false
                fun measure(mean: DoubleArray, previous: DoubleArray? = null) {
                    if (calibrated == null) return
                    val distance = ContinuousTypingProfile.distance(reference, mean)
                    if (wide && owner != actor && distance < PersonalTypingRisk.CAP) {
                        val cost = calibrated.score(reference, mean)
                        closest = minOf(closest, cost)
                        if (distance >= 4.0) closestNew = minOf(closestNew, cost)
                    }
                    fun equalMatch(probe: DoubleArray) =
                        ContinuousTypingProfile.distance(reference, probe) < PersonalTypingRisk.CAP &&
                            ContinuousTypingProfile.residual(reference, probe).sumOf { kotlin.math.abs(it) } <
                                PersonalTypingRisk.LIMIT
                    if (equalMatch(mean) || previous != null && distance < PersonalTypingRisk.CAP &&
                        equalMatch(DoubleArray(mean.size) { (previous[it] + mean[it]) / 2.0 })) flat = true
                    val next = calibrated.assess(reference, mean, previous)
                    if (next == BehaviorRiskLevel.LOW || level == BehaviorRiskLevel.ELEVATED) level = next
                }
                for ((position, mean) in attempt.withIndex()) {
                    measure(mean, if (wide) null else attempt.getOrNull(position - 1))
                    val score = -ContinuousTypingProfile.distance(reference, mean)
                    best = maxOf(best, score)
                    val signal = if (ContinuousTypingProfile.matches(reference, mean))
                        ContinuousTypingSignal.CONSISTENT else ContinuousTypingSignal.RECHECK
                    if (signal == ContinuousTypingSignal.CONSISTENT) recognized = true
                    if (!pooled && result != BehaviorVerdict.RECOGNIZED) result = risk.observe(signal)
                }
                risk.close()
                var pooledScore = best
                if (pooled) {
                    var match = recognized
                    val start = index * stride * group
                    val blocks = other.second.subList(start, start + attempt.size * group)
                    // Identical input budget. No key outside this attempt may influence a score.
                    for (length in group..blocks.size step group) {
                        for (offset in 0..blocks.size - length step if (sliding) 1 else group) {
                            if (length == group && offset % group == 0) continue
                            val span = blocks.subList(offset, offset + length)
                            val mean = DoubleArray(reference.size) { i -> span.sumOf { it[i] / length } }
                            if (wide) measure(mean)
                            pooledScore = maxOf(pooledScore, -ContinuousTypingProfile.distance(reference, mean))
                            if (ContinuousTypingProfile.matches(reference, mean)) match = true
                        }
                    }
                    result = when {
                        match -> BehaviorVerdict.RECOGNIZED
                        attempt.size < limit -> BehaviorVerdict.INSUFFICIENT_DATA
                        else -> BehaviorVerdict.REJECTED
                    }
                }
                report(owner, if (owner == actor) "g" else "r",
                    recognized, result, best, pooledScore, if (personal) level else null, flat)
            }
        }
        calibrated?.clear()
    }
    if (wide) println("minimum $closest $closestNew")
}

fun main(args: Array<String>) {
    require(System.console() == null)
    val risk = args.size == 2 && args[1] in listOf("risk", "wide")
    require(args.size == 1 || risk)
    when (val corpus = args.first()) {
        "phrase", "touch" -> phrases(corpus == "touch")
        "disjoint", "shifted", "pool-disjoint", "pool-shifted", "long-disjoint", "long-shifted",
        "slide-disjoint", "slide-shifted", "single" -> continuous(corpus, risk, args.last() == "wide")
        "ink", "rolling", "finger" -> {
            val source = if (corpus == "finger") BehaviorSource.FINGER else BehaviorSource.STYLUS
            for ((index, subjects) in readHandwriting().values.withIndex())
                challenge(subjects, source, corpus != "ink", index * 1000, risk)
        }
        else -> error("Unknown corpus")
    }
    println("end")
}
