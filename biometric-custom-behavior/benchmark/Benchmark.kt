package dev.skomlach.biometric.compat.engine.internal.behavior

import java.util.Locale

/** Offline matcher evaluation. Receives only numeric rows from evaluate.py, never Android extras. */
private class Subject {
    val enrollment = mutableListOf<BehaviorSample>()
    val genuine = mutableListOf<BehaviorSample>()
    val imitations = mutableListOf<Pair<Int, BehaviorSample>>()
}

private class Trials(private val kind: Kind, private val source: BehaviorSource) {
    private var attempts = 0
    private var invalid = 0
    var matches = 0
        private set
    val valid: Int get() = attempts - invalid

    fun compare(refs: List<BehaviorSample>, probe: BehaviorSample, experiment: MutableList<Trial>?) {
        attempts++
        if (!probe.usable(source)) {
            invalid++
            return
        }
        val score = BehaviorMatcher.score(refs, probe, source)
        val accepted = BehaviorMatcher.matches(score, probe, source)
        if (accepted) matches++
        experiment?.add(Trial(kind, accepted, features(refs, probe, score.total)))
    }

    fun report(name: String) {
        val errors = if (kind == Kind.GENUINE) valid - matches else matches
        val rate = if (valid == 0) "n/a" else "%.2f%%".format(Locale.ROOT, 100.0 * errors / valid)
        println("$name $errors/$valid ($rate), rejected before matching $invalid/$attempts")
    }
}

internal fun BehaviorSample.usable(source: BehaviorSource) =
    hasValidStructure() && hasRequiredDataForMode() && qualityIssue(source) == BehaviorQualityIssue.NONE &&
        BehaviorMatcher.consistent(listOf(this), source)

internal fun parse(source: BehaviorSource, fields: List<String>): BehaviorSample {
    if (source == BehaviorSource.STYLUS) {
        require(fields.size % 5 == 0)
        val points = fields.chunked(5) { p ->
            BehaviorPoint(p[0].toFloat(), p[1].toFloat(), p[2].toLong(), p[3].toFloat(), strokeId = p[4].toInt())
        }
        return BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), points)
    }
    require(fields.size == 20)
    // Both studies use one fixed ten-character phrase. Only equality and length matter.
    return BehaviorSample(BehaviorMode.TYPING, "0123456789",
        fields.take(10).map(String::toLong), fields.drop(10).map(String::toLong), emptyList())
}

// Pinned session 1, sorted owner order. Minimum genuine matches and maximum false
// matches per profile. Apply the limits for the requested enrollment policy.
// These counts stay in the offline harness. Never print individual results.
private fun cmuLimits(policy: EnrollmentPolicy): List<Pair<Int, Int>> {
    val adaptive = policy != EnrollmentPolicy.STANDARD
    val extended = policy == EnrollmentPolicy.EXTENDED
    return listOf(
        0 to 0, 2 to 336, 5 to 362, 114 to 67, 5 to 10, 57 to 196, 184 to 430, 1 to 480, 0 to 53,
        3 to 14, 2 to 101, 95 to 2, 287 to 325, 0 to 1,
        when {
            extended -> 8 to 15
            adaptive -> 7 to 38
            else -> 4 to 39
        },
        2 to 3, if (extended) 10 to 10 else 1 to 23, 3 to 1,
        if (adaptive) 138 to 7 else 64 to 9, 39 to 55, 239 to 990,
        13 to 0, 219 to 277, 21 to 221, if (adaptive) 10 to 95 else 16 to 109, 12 to 10,
        17 to 549, 0 to 1, 0 to 6, if (extended) 6 to 0 else 0 to 0,
        2 to 0, 15 to 81, 27 to 20, 44 to 40, 2 to 0, 16 to 69,
        0 to 31, if (extended) 38 to 0 else 8 to 0, if (extended) 17 to 1 else 1 to 1,
        1 to 0, if (extended) 2 to 0 else 0 to 0, 7 to 118, 0 to 0, 8 to 183, 55 to 489, 9 to 0,
        92 to 10, 0 to 1, 231 to 2223, 4 to 440, 34 to 688
    )
}
// Use the same enrollment reserve for training and exhaustive evaluation.
private fun rollingPairs(
    subjects: Map<Int, Subject>, source: BehaviorSource, exhaustive: Boolean,
    policy: EnrollmentPolicy, checkOwners: Boolean
) {
    val split = subjectSplit(subjects.keys)
    val channel = when (source) {
        BehaviorSource.KEYS -> BehaviorChannel.TOUCH_KEYS
        BehaviorSource.HARDWARE -> BehaviorChannel.HARDWARE_KEYS
        BehaviorSource.STYLUS -> BehaviorChannel.STYLUS
        else -> error("Unsupported training source")
    }
    val reserve = if (source == BehaviorSource.STYLUS) 3 else 0
    val totals = Kind.entries.associateWith { Trials(it, source) }
    val genuine = totals.getValue(Kind.GENUINE)
    val impostors = totals.getValue(Kind.IMPOSTOR)
    val limits = if (checkOwners) cmuLimits(policy) else null
    var regressions = 0
    var genuineRegressions = 0
    var enrolled = 0
    var original = 0
    var invalid = 0
    for ((owner, subject) in subjects) {
        val group = split.getValue(owner)
        var refs = emptyList<BehaviorSample>()
        for (sample in subject.enrollment + subject.genuine.take(reserve)) {
            if (sample.usable(source)) refs = BehaviorMatcher.nextEnrollment(refs, sample, source) ?: refs
            if (refs.size == BehaviorMatcher.REQUIRED) break
        }
        if (refs.size != BehaviorMatcher.REQUIRED) continue
        check(BehaviorMatcher.consistent(refs, source))
        if (refs == subject.enrollment) original++
        enrolled++
        fun compare(sample: BehaviorSample, kind: Kind) {
            if (exhaustive) {
                totals.getValue(kind).compare(refs, sample, null)
                return
            }
            if (!sample.usable(source)) {
                invalid++
                return
            }
            // Only for the subprocess pipe to train.py. Never log these distances.
            val input = BehaviorFeatures.input(channel, refs, sample)
            val score = BehaviorMatcher.score(refs, sample, source, modelBound = true)
            val accepted = BehaviorMatcher.matches(score, sample, source)
            println("$group,${kind.ordinal},${if (accepted) 1 else 0},${input.joinToString(",")}")
        }
        val genuineBefore = genuine.matches
        val genuineValidBefore = genuine.valid
        subject.genuine.drop(reserve).forEach { compare(it, Kind.GENUINE) }
        val matchesBefore = impostors.matches
        val validBefore = impostors.valid
        for ((other, candidate) in subjects) {
            if (owner == other || (!exhaustive && split.getValue(other) != group)) continue
            val probes = candidate.genuine.drop(reserve)
            if (exhaustive) probes.forEach { compare(it, Kind.IMPOSTOR) }
            else if (probes.isNotEmpty()) compare(probes[owner % probes.size], Kind.IMPOSTOR)
        }
        if (limits != null) {
            check(genuine.valid - genuineValidBefore == 350 && impostors.valid - validBefore == 17_500)
            val (minimumGenuine, maximumFalse) = limits[enrolled - 1]
            if (genuine.matches - genuineBefore < minimumGenuine) genuineRegressions++
            if (impostors.matches - matchesBefore > maximumFalse) regressions++
        }
        for ((signer, imitation) in subject.imitations) {
            if (exhaustive || (signer == -1 && group == 3) || split[signer] == group) compare(imitation, Kind.IMITATION)
        }
    }
    check(enrolled > 0)
    if (limits != null) {
        check(enrolled == limits.size)
        println("Owners above false match limit $regressions/$enrolled")
        println("Owners below genuine match minimum $genuineRegressions/$enrolled")
    }
    val detail = when (policy) {
        EnrollmentPolicy.STANDARD -> "first three $original"
        EnrollmentPolicy.ADAPTIVE -> "adaptive selection"
        EnrollmentPolicy.EXTENDED -> "extended selection"
    }
    System.err.println("$source enrolled $enrolled/${subjects.size} ($detail)")
    if (exhaustive) {
        totals.getValue(Kind.GENUINE).report("False non-match")
        totals.getValue(Kind.IMPOSTOR).report("Zero-effort false match")
        if (source == BehaviorSource.STYLUS) totals.getValue(Kind.IMITATION).report("Imitation match")
    } else System.err.println("Unusable probes $invalid")
}

fun main(args: Array<String>) {
    if (args.size == 2 && args[0] == "HARDWARE") {
        when (args[1]) {
            "--study-cmu" -> return KeyboardStudy.run(cmu = true)
            "--study-keyrecs" -> return KeyboardStudy.run(cmu = false)
            "--transfer-cmu" -> return KeyboardStudy.run(cmu = true, transfer = true)
            "--transfer-keyrecs" -> return KeyboardStudy.run(cmu = false, transfer = true)
        }
    }
    val options = args.drop(1)
    require("--adaptive" !in options || "--extended" !in options)
    val policy = when {
        "--extended" in options -> EnrollmentPolicy.EXTENDED
        "--adaptive" in options -> EnrollmentPolicy.ADAPTIVE
        else -> EnrollmentPolicy.STANDARD
    }
    val checkOwners = "--check-owners" in options
    val report = options.filterNot { it == "--adaptive" || it == "--extended" || it == "--check-owners" }
    require(args.isNotEmpty() && options.distinct() == options &&
        (report.isEmpty() || report == listOf("--all-pairs") ||
            report == listOf("--training-pipe") && System.console() == null))
    val source = BehaviorSource.valueOf(args.first())
    require(policy == EnrollmentPolicy.STANDARD || source == BehaviorSource.HARDWARE)
    require(policy != EnrollmentPolicy.EXTENDED || "--training-pipe" !in options)
    require(!checkOwners || source == BehaviorSource.HARDWARE && report == listOf("--all-pairs"))
    val subjects = sortedMapOf<Int, Subject>()
    System.`in`.bufferedReader().forEachLine { line ->
        val parts = line.split(' ')
        val user = subjects.getOrPut(parts[0].toInt()) { Subject() }
        val sample = parse(source, parts.drop(2))
        when (parts[1].substringBefore(':')) {
            "reference" -> user.enrollment += sample
            "genuine" -> user.genuine += sample
            "imitation" -> user.imitations += parts[1].substringAfter(':').toInt() to sample
            else -> error("Unknown trial type")
        }
    }
    // Never publish a partial report if a producer stops at a complete subject boundary.
    val expected = when (source) {
        BehaviorSource.KEYS -> Triple(56, 2688, 0)
        BehaviorSource.HARDWARE -> Triple(51, 17850, 0)
        BehaviorSource.STYLUS -> Triple(70, 819, 998)
        else -> error("Unsupported corpus")
    }
    require(Triple(subjects.size, subjects.values.sumOf { it.genuine.size },
        subjects.values.sumOf { it.imitations.size }) == expected)
    val reserved = when (policy) {
        EnrollmentPolicy.STANDARD -> BehaviorMatcher.REQUIRED
        EnrollmentPolicy.ADAPTIVE -> BehaviorMatcher.REQUIRED + 1
        EnrollmentPolicy.EXTENDED -> 2 * BehaviorMatcher.REQUIRED
    }
    require(subjects.values.all { it.enrollment.size == reserved && it.genuine.isNotEmpty() })
    if (policy != EnrollmentPolicy.STANDARD) {
        val attempts = IntArray(reserved + 1)
        var replaced = 0
        for (subject in subjects.values) {
            var step = BehaviorMatcher.EnrollmentStep(emptyList())
            for ((index, sample) in subject.enrollment.withIndex()) {
                check(sample.usable(source))
                step = checkNotNull(step.advance(sample, source, policy))
                if (step.samples.size == BehaviorMatcher.REQUIRED) {
                    attempts[index + 1]++
                    break
                }
            }
            check(step.samples.size == BehaviorMatcher.REQUIRED && step.additionalSamplesRequired == 0)
            if (step.samples.last() !== subject.enrollment[BehaviorMatcher.REQUIRED - 1]) replaced++
            subject.enrollment.clear()
            subject.enrollment.addAll(step.samples)
        }
        if (policy == EnrollmentPolicy.EXTENDED) {
            val counts = (BehaviorMatcher.REQUIRED..reserved).joinToString { "$it=${attempts[it]}" }
            System.err.println("Captures $counts, replacements $replaced")
        } else System.err.println("Additional captures ${attempts[4]}/${subjects.size}, replacements $replaced")
    }
    if (report.isNotEmpty()) return rollingPairs(subjects, source, report.single() == "--all-pairs", policy, checkOwners)
    val genuine = Trials(Kind.GENUINE, source)
    val random = Trials(Kind.IMPOSTOR, source)
    val skilled = Trials(Kind.IMITATION, source)
    val split = subjectSplit(subjects.keys)
    val groups = List(GROUPS) { mutableListOf<Trial>() }
    var enrolled = 0
    var unusable = 0
    for ((owner, subject) in subjects) {
        val refs = subject.enrollment
        if (!refs.all { it.usable(source) }) {
            unusable++
            continue
        }
        if (!BehaviorMatcher.consistent(refs, source)) continue
        enrolled++
        val group = split.getValue(owner)
        val trials = groups[group]
        subject.genuine.forEach { genuine.compare(refs, it, trials) }
        for ((signer, sample) in subject.imitations) {
            // -1 denotes a forger with no genuine samples in the corpus.
            val unseen = signer == -1 || split.getValue(signer) == group
            skilled.compare(refs, sample, trials.takeIf { unseen })
        }
        for ((other, candidate) in subjects) {
            if (other == owner) continue
            random.compare(refs, candidate.genuine[owner % candidate.genuine.size],
                trials.takeIf { group == split.getValue(other) })
        }
    }
    val inconsistent = subjects.size - enrolled - unusable
    println("$source enrolled $enrolled/${subjects.size}, unusable $unusable, inconsistent $inconsistent")
    genuine.report("False non-match")
    random.report("Zero-effort false match")
    if (source == BehaviorSource.STYLUS) skilled.report("Imitation match")
    check(enrolled > 0)
    compareModels(groups)
}
