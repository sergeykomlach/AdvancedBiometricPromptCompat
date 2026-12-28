package dev.skomlach.biometric.compat.engine.internal.behavior

private typealias Subjects = Map<Int, Captures>
private val fingerTool = HandwritingTool.FINGER
private val continuous = HandwritingMode.CONTINUOUS_HANDWRITING

// Offline only. Keep the original triple if no later consecutive triple qualifies.
// Decide before seeing the second visit, other writers or any test probe.
private fun Captures.reselect(
    token: Any, last: BehaviorSample, eligible: (List<List<BehaviorPoint>>) -> Boolean
): BehaviorChallenge? {
    val firstEnd = enrollment.indexOfFirst { it === last }
    check(firstEnd >= 0)
    for (end in firstEnd + 1..enrollment.lastIndex) {
        val batch = enrollment.subList(end + 1 - BehaviorMatcher.REQUIRED, end + 1)
        val points = batch.map { it.strokePoints }
        val next = BehaviorChallenge.enrollFingerWriting(token, points) ?: continue
        if (next.fingerSuitability == FingerProfileSuitability.REPEATABLE) {
            if (eligible(points)) return next
            next.close()
            return null
        }
        next.close()
    }
    return null
}

private enum class Study {
    SEQUENCE, SUITABILITY, RESELECT, DISTINCTIVENESS, POPULATION;

    fun cohort(owner: Int, subjects: Subjects, fixed: Boolean, imitations: Set<Int> = emptySet()) =
        if (this == DISTINCTIVENESS || this == POPULATION)
            DistinctivenessStudy(owner, subjects, imitations, fixed, compact = this == POPULATION)
        else null
}

// Only aggregate counters leave the Python parent. A group never spans actors or visits.
private fun fixed(subjects: Subjects, forgeries: Map<Int, Subjects>, study: Study, offset: Int = 0) {
    val assess = study != Study.SEQUENCE
    for ((owner, data) in subjects) {
        val id = owner + offset
        val token = Any()
        val refs = data.references(BehaviorSource.FINGER)
        val profile = BehaviorChallenge.enrollFingerWriting(token, refs.map { it.strokePoints })
        if (profile == null) {
            println("skip $id")
            continue
        }
        profile.use {
            val cohort = study.cohort(owner, subjects, true, forgeries.filterValues { owner in it }.keys)
            val original = cohort?.assess(refs.map { it.strokePoints })
            var replacement: String? = null
            val alternative = if ((study == Study.RESELECT || cohort != null) &&
                profile.fingerSuitability != FingerProfileSuitability.REPEATABLE
            ) data.reselect(token, refs.last()) { points ->
                replacement = cohort?.assess(points)
                cohort == null || cohort.eligible(replacement)
            } else null
            val later = data.laterEnrollment.map { it.strokePoints }
            val added = profile.addTrustedFingerSession(token, 1, later) { true }
            val status = when (study) {
                Study.SEQUENCE -> ""
                Study.SUITABILITY -> " ${requireNotNull(profile.fingerSuitability)}"
                Study.RESELECT -> if (alternative == null) " ORIGINAL" else " RESELECTED"
                Study.DISTINCTIVENESS, Study.POPULATION -> " $original/${replacement ?: "NONE"}"
            }
            println("enrolled $id ${if (added) 1 else 0}$status")
            fun accepted(result: BehaviorChallenge.Assessment?) =
                result != null && (result.legacy || !assess && result.fingerRisk == BehaviorRiskLevel.LOW)
            fun series(kind: String, samples: List<BehaviorSample>) {
                val results = samples.map { profile.study(it) }
                val selected = alternative?.let { other -> samples.map { other.study(it) } } ?: results
                val keys = samples.map(::fingerprintFingerPath)
                for ((i, a) in results.withIndex()) {
                    // Never let a replacement silently change which trials count.
                    check((a == null) == (selected[i] == null))
                    val old = accepted(a)
                    val chosen = accepted(selected[i]) || cohort != null && old
                    val personal = !assess && a?.personalRecovery == true
                    report(id, kind + "single", old, verdict(a != null, chosen || personal), 0.0, 0.0)
                    if (i == 0) continue
                    val b = results[i - 1]
                    val valid = b != null && a != null && keys[i - 1] != keys[i]
                    val before = accepted(b)
                    val first = accepted(selected[i - 1]) || cohort != null && before
                    // A terminal invalid first capture stops both arms. Keep early successes
                    // in either arm even when the second capture is unusable.
                    val baseline = before || valid && old
                    val flat = !assess && valid && b!!.confirmedBy(a!!, personalized = false)
                    val pair = !assess && valid && b!!.confirmedBy(a!!)
                    val label = if (i % 2 == 1) "pair" else "shift"
                    report(id, kind + label, baseline, verdict(valid || before || first, first || valid && chosen || pair),
                        if (flat) 1.0 else 0.0, 0.0)
                }
            }
            alternative.use {
                it?.addTrustedFingerSession(token, 1, later) { true }
                for ((actor, other) in subjects)
                    series(cohort?.kind(actor) ?: if (actor == owner) "g" else "r", other.probes)
                for (actors in forgeries.values) actors[owner]?.let { group -> series("i", group.imitations) }
            }
        }
    }
}

private fun verdict(valid: Boolean, recognized: Boolean) = when {
    !valid -> null
    recognized -> BehaviorVerdict.RECOGNIZED
    else -> BehaviorVerdict.REJECTED
}

// MMG supplies separate prompted glyphs, not words. Screen captures before forming windows.
// Rotate through letter/speed cells, independently within the two disjoint alphabets.
private fun letters(groups: Map<Int, Subjects>, digits: Boolean): Subjects {
    val writers = groups.values.flatMap { it.keys }.distinct()
    var invalid = 0
    var unused = 0
    val result = writers.associateWith { writer ->
        val data = Captures()
        for ((training, destination) in listOf(true to data.enrollment, false to data.probes)) {
            val cells = groups.toSortedMap().filterKeys {
                (if (digits) it in 0..3 else (it / 3).toChar() in "DHIN") == training
            }
            val captures = cells.values.map { subjects ->
                val row = subjects.getValue(writer)
                (row.enrollment + row.probes).filter {
                    val valid = HandwritingProfile.capture(it.strokePoints) != null
                    if (!valid) invalid++
                    valid
                }
            }
            val ordered = (0 until captures.maxOf { it.size }).flatMap { n -> captures.mapNotNull { it.getOrNull(n) } }
            val budget = if (training) continuous.enrollmentWords else 2 * continuous.windowWords
            val size = if (training) minOf(budget, ordered.size) else ordered.size / budget * budget
            unused += ordered.size - size
            destination.addAll(ordered.take(size))
        }
        data
    }
    System.err.println("Invalid glyphs $invalid, valid beyond budget or tail $unused")
    return result
}

private fun style(subjects: Subjects, study: Study) {
    for ((owner, data) in subjects) {
        val refs = data.enrollment.map { it.strokePoints }
        val baseline = continuous.enroll(refs, fingerTool)
        if (baseline == null) {
            println("skip $owner")
            continue
        }
        baseline.close()
        val cohort = study.cohort(owner, subjects, fixed = false)
        val separation = cohort?.assess(refs)
        val status = when {
            separation != null -> " $separation"
            study == Study.SUITABILITY -> requireNotNull(continuous.enrollWithFingerStyle(refs, fingerTool)).use {
                " ${requireNotNull(it.fingerSuitability)}"
            }
            else -> ""
        }
        val suggest = study == Study.SEQUENCE || cohort?.eligible(separation) == true
        println("enrolled $owner 0$status")
        for ((actor, other) in subjects) {
            val kind = cohort?.kind(actor) ?: if (actor == owner) "g" else "r"
            for (batch in other.probes.chunked(continuous.windowWords * 2)) {
                require(batch.size == continuous.windowWords * 2)
                requireNotNull(continuous.enroll(refs, fingerTool)).use { old ->
                    requireNotNull(continuous.enrollWithFingerStyle(refs, fingerTool)).use { candidate ->
                        var valid = true
                        var match = false
                        for (word in batch) {
                            val a = old.observe(word.strokePoints, fingerTool)
                            val b = candidate.observe(word.strokePoints, fingerTool)
                            match = a == HandwritingSignal.CONSISTENT
                            check(match == (b == HandwritingSignal.CONSISTENT))
                            valid = a != HandwritingSignal.UNAVAILABLE && b != HandwritingSignal.UNAVAILABLE
                            if (!valid || match) break
                        }
                        report(owner, kind, match, verdict(valid, match || suggest && candidate.fingerStyleRecoverySuggested),
                            0.0, 0.0)
                    }
                }
            }
        }
    }
}

fun main(args: Array<String>) {
    require(args.size in 1..2)
    val study = when (args.getOrNull(1)) {
        null -> Study.SEQUENCE
        "--suitability" -> Study.SUITABILITY
        "--reselect" -> Study.RESELECT
        "--distinctiveness" -> Study.DISTINCTIVENESS
        "--population" -> Study.POPULATION
        else -> error("Unknown study")
    }
    require(study != Study.RESELECT || args.first() in setOf("mobisig", "mmg-fixed", "digits-fixed"))
    val groups = readHandwriting()
    if (study == Study.POPULATION && System.getProperty("finger.exportReference") == "true") {
        // Explicit offline export. No probes or matching outcomes select this reference.
        val signatures = args.first() == "mobisig"
        require(signatures || args.first() == "digits")
        val subjects = if (signatures) groups.remove(0)!! else letters(groups, digits = true)
        val reference = subjects.keys.sorted().firstNotNullOfOrNull { owner ->
            val reserved = if (signatures) groups.filterValues { owner in it }.keys else emptySet()
            study.cohort(owner, subjects, signatures, reserved)?.summary?.takeIf { it.writerCount >= 8 }
        }
        println(requireNotNull(reference).encode().joinToString("") { "%02x".format(it) })
        return
    }
    when (args.first()) {
        "mmg", "digits" -> style(letters(groups, args.first() == "digits"), study)
        "mmg-fixed", "digits-fixed" -> {
            val stride = groups.values.maxOf { it.keys.max() } + 1
            groups.values.forEachIndexed { index, subjects -> fixed(subjects, emptyMap(), study, index * stride) }
        }
        "plucoll" -> style(groups.getValue(-1), study)
        "mobisig" -> fixed(groups.remove(0)!!, groups, study)
        else -> error("Unknown protocol")
    }
    println("end")
}
