package dev.skomlach.biometric.compat.engine.internal.behavior

/** Local numeric pipe. Every line contains both decisions for one owner and the same probe. */
private fun pair(owner: Int, kind: String, before: Boolean, after: Boolean?) {
    val result = when (after) {
        null -> null
        true -> BehaviorVerdict.RECOGNIZED
        false -> BehaviorVerdict.REJECTED
    }
    report(owner, kind, before, result, 0.0, 0.0)
}

private class PenTrials {
    val enrollment = mutableListOf<List<StylusPoint>>()
    val genuine = mutableListOf<List<StylusPoint>>()
    val imitation = mutableListOf<List<StylusPoint>>()
}

private fun pen() {
    val subjects = mutableMapOf<Int, PenTrials>()
    val input = System.`in`.bufferedReader()
    while (true) {
        val line = requireNotNull(input.readLine())
        if (line == "end") break
        val fields = line.split(' ')
        val trials = subjects.getOrPut(fields[0].toInt()) { PenTrials() }
        require(fields[2] == "7" && (fields.size - 3) % 7 == 0)
        val points = List((fields.size - 3) / 7) { i ->
            val j = i * 7 + 3
            StylusPoint(BehaviorPoint(fields[j].toFloat(), fields[j + 1].toFloat(),
                fields[j + 2].toLong(), fields[j + 4].toFloat(), strokeId = fields[j + 3].toInt()),
                fields[j + 5].toFloat(), fields[j + 6].toFloat())
        }
        when (fields[1]) {
            "ref" -> trials.enrollment.add(points)
            "probe" -> trials.genuine.add(points)
            "imitation" -> trials.imitation.add(points)
            else -> error("Unknown role")
        }
    }
    for ((owner, trials) in subjects) {
        val anchors = trials.enrollment.take(BehaviorMatcher.REQUIRED)
        val profile = StylusSignatureProfile.enroll(anchors)
        if (profile == null) {
            println("skip $owner")
            continue
        }
        println("enrolled $owner 0")
        profile.use {
            fun trial(kind: String, probe: List<StylusPoint>) {
                // Isolate replay history without a verification bypass in the Android artifact.
                checkNotNull(StylusSignatureProfile.enroll(anchors)).use { trial ->
                    val verdict = trial.observe(probe) ?: return pair(owner, kind, false, null)
                    val accepted = verdict == BehaviorVerdict.RECOGNIZED
                    pair(owner, kind, accepted, accepted || trial.recoverySuggested)
                }
            }
            for ((actor, other) in subjects) for (probe in other.genuine)
                trial(if (owner == actor) "g" else "r", probe)
            for (probe in trials.imitation) trial("i", probe)
        }
    }
}

private class KeyboardTrials {
    val visits = List(4) { mutableListOf<DoubleArray>() }

    fun reference(index: Int): ContinuousTypingProfile? {
        val base = visits[index].take(ContinuousTypingProfile.ENROLL)
        if (base.size != ContinuousTypingProfile.ENROLL) return null
        val profile = ContinuousTypingProfile()
        for (window in base) if (profile.add(window) == ContinuousTypingSignal.UNAVAILABLE) return null
        return profile
    }
}

private fun keys(count: Int, limit: Int, shifted: Boolean) {
    require(count in 2..3 && limit in listOf(1, 2, 4))
    val subjects = mutableMapOf<Int, KeyboardTrials>()
    readTypingWindows(4) { actor, visit, window ->
        require(actor >= 0 && (actor < 10000 || visit == 4))
        val trials = subjects.getOrPut(actor) { KeyboardTrials() }
        if (window != null) trials.visits[visit - 1].add(window)
    }
    val group = ContinuousTypingProfile.VERIFY
    for ((owner, data) in subjects) {
        if (owner >= 10000) continue // External attackers only.
        val token = Any()
        val trusted = TrustedTypingProfile(token)
        val enrolled = (0 until count).all { n ->
            val first = data.reference(n) ?: return@all false
            val ok = trusted.enroll(token, 1, n + 1L, first) { true }
            first.clear()
            ok
        }
        if (!enrolled) {
            trusted.close()
            println("skip $owner")
            continue
        }
        println("enrolled $owner 1")
        for ((actor, other) in subjects) {
            val chunks = other.visits.last().windowed(group, group)
            for (attempt in chunks.windowed(limit, if (shifted) 1 else limit, partialWindows = true)) {
                val first = requireNotNull(data.reference(0))
                val multi = ContinuousTypingProfile()
                check(multi.bind(trusted, token))
                var old = false
                var new = false
                var valid = true
                for (chunk in attempt) {
                    for (block in chunk) {
                        val original = first.add(block)
                        val actual = multi.add(block)
                        if (original == ContinuousTypingSignal.UNAVAILABLE || actual == ContinuousTypingSignal.UNAVAILABLE) {
                            valid = false
                            break
                        }
                        check(original == actual)
                        if (original == null) continue
                        val recognized = original == ContinuousTypingSignal.CONSISTENT
                        old = old || recognized || first.personalRisk == BehaviorRiskLevel.LOW
                        new = new || recognized || multi.personalRisk == BehaviorRiskLevel.LOW
                    }
                    if (!valid) break
                }
                first.clear()
                multi.clear()
                check(valid) { "Incomparable trial: repeated or invalid window" }
                pair(owner, if (actor == owner) "g" else "r", old, new)
            }
        }
        trusted.close()
    }
}

fun main(args: Array<String>) {
    require(System.console() == null)
    if (args.first() == "pen") pen()
    else {
        require(args.size == 4 && args.first() == "keys")
        keys(args[1].toInt(), args[2].toInt(), args[3].toBooleanStrict())
    }
    println("end")
}
