package dev.skomlach.biometric.compat.engine.internal.behavior

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

// Kotlin reproduction of SigStat DtwClassifier with its default Manhattan metric
// and multiplier. Each pair occurs twice in the symmetric training matrix.
private class SigStatRule(private val paths: List<List<BehaviorPoint>>) {
    private fun dtw(a: List<BehaviorPoint>, b: List<BehaviorPoint>) =
        BehaviorScorer.dynamicTimeWarpingDistance(a, b, window = maxOf(a.size, b.size)) { p, q ->
            abs(p.x.toDouble() - q.x) + abs(p.y.toDouble() - q.y)
        } * maxOf(a.size, b.size)

    private val threshold: Double

    init {
        val pairs = paths.indices.flatMap { i ->
            (0 until i).map { j -> dtw(paths[i], paths[j]) }
        }.filter { it > 0.0 }
        require(pairs.isNotEmpty())
        val mean = pairs.average()
        val variance = 2 * pairs.sumOf { (it - mean) * (it - mean) } / (2 * pairs.size - 1)
        threshold = mean + sqrt(variance)
    }

    fun cost(probe: List<BehaviorPoint>) = paths.map { dtw(it, probe) }.average() / threshold
}

private fun BehaviorSample.path() =
    BehaviorScorer.normalize(BehaviorScorer.resampleByPathLength(strokePoints))

// Based on Dwivedi et al.'s position, velocity and acceleration descriptors.
// Unordered mean over individual pen-down runs instead of sparse coding and SVM.
private fun orientations(samples: List<BehaviorSample>): DoubleArray {
    val bins = 10
    val pooled = DoubleArray(3 * bins)
    var count = 0
    fun slope(input: DoubleArray) = DoubleArray(input.size - 4) { i ->
        (2 * (input[i + 4] - input[i]) + input[i + 3] - input[i + 1]) / 4
    }
    for (sample in samples) for (stroke in sample.strokePoints.groupBy { it.strokeId }.values) {
        if (stroke.size < 9) continue
        val cx = stroke.sumOf { it.x.toDouble() } / stroke.size
        val cy = stroke.sumOf { it.y.toDouble() } / stroke.size
        var x = DoubleArray(stroke.size) { stroke[it].x - cx }
        var y = DoubleArray(stroke.size) { stroke[it].y - cy }
        for (order in 0..2) {
            if (order > 0) {
                x = slope(x)
                y = slope(y)
            }
            val h = DoubleArray(bins)
            for (i in x.indices) {
                val angle = atan2(y[i], x[i])
                val bin = ((if (angle < 0) angle + 2 * PI else angle) * bins / (2 * PI)).toInt() % bins
                h[bin] += hypot(x[i], y[i])
            }
            val norm = sqrt(h.sumOf { it * it })
            if (norm > 0) for (i in h.indices) pooled[order * bins + i] += h[i] / norm
        }
        count++
    }
    check(count > 0)
    return DoubleArray(pooled.size) { pooled[it] / count }
}

private fun checkClassifier() {
    // Independent outputs from SigStat Train/Test and ExactDtwWikipedia in C#.
    fun path(y: Float) = listOf(BehaviorPoint(0f, 0f, 0), BehaviorPoint(1f, y, 1), BehaviorPoint(2f, 3f, 2))
    val model = SigStatRule(listOf(path(1f), path(2f), path(4f)))
    val scores = listOf(0.6545084971874737, 0.7696723314583158, 0.5393446629166316, 0.3665989115103685)
    for ((i, y) in listOf(0f, 3f, 5f, 6f).withIndex()) {
        check(abs(1 - model.cost(path(y)) / 2 - scores[i]) < 1e-12)
    }
}

private enum class Outcome { FIRST, RETRY, REJECT }

private class Comparison {
    private class Trial(val owner: Int, val genuine: Boolean, val previous: Outcome, val current: Outcome, val cost: Double)
    private val trials = mutableListOf<Trial>()
    var enrolled = 0

    fun add(owner: Int, genuine: Boolean, previous: Outcome, current: Outcome, cost: Double) {
        require(cost.isFinite())
        trials += Trial(owner, genuine, previous, current, cost)
    }

    fun report(name: String, sigStat: Boolean = false, retry: Boolean = false): Boolean {
        fun accepted(outcome: Outcome) = outcome == Outcome.FIRST || (retry && outcome == Outcome.RETRY)
        val impostors = trials.filterNot { it.genuine }
        val genuine = trials.filter { it.genuine }
        val budget = impostors.count { accepted(it.previous) }
        require(genuine.isNotEmpty() && budget < impostors.size)
        // Diagnostic only. Exclude the whole tied block at the first excessive impostor.
        val boundary = impostors.map { it.cost }.sorted()[budget]
        println("$name enrolled $enrolled, genuine ${genuine.size}, impostors ${impostors.size}")
        fun counts(method: String, accept: (Trial) -> Boolean): Boolean {
            val byOwner = trials.groupBy { it.owner }.values
            val deltas = byOwner.map { rows ->
                val local = rows.filter { it.genuine }
                local.count(accept) - local.count { accepted(it.previous) }
            }
            val higher = byOwner.count { rows ->
                val local = rows.filterNot { it.genuine }
                local.count(accept) > local.count { accepted(it.previous) }
            }
            println("$method genuine ${genuine.count(accept)}, random ${impostors.count(accept)}, " +
                "better ${deltas.count { it > 0 }}, worse ${deltas.count { it < 0 }}, higher FAR $higher")
            return higher == 0 && deltas.none { it < 0 }
        }
        counts("Existing") { accepted(it.previous) }
        if (sigStat) counts("SigStat rule default") { it.cost <= 1.0 }
        counts("Reference at pooled budget") { it.cost < boundary }
        return sigStat || counts("Candidate") { accepted(it.current) }
    }
}

private fun compareFixed(prompts: Collection<Map<Int, Captures>>, name: String) {
    val result = Comparison()
    val tool = HandwritingTool.STYLUS
    val source = BehaviorSource.STYLUS
    val mode = HandwritingMode.HANDWRITING
    for (subjects in prompts) {
        val probes = subjects.mapValues { (_, data) ->
            data.probes.filter { it.usable(source) }.map { it to it.path() }
        }
        for ((owner, data) in subjects) {
            val refs = data.references(source)
            if (refs.size != mode.enrollmentWords) continue
            val model = SigStatRule(refs.map { it.path() })
            val words = refs.map { it.strokePoints }
            result.enrolled++
            for ((actor, attempts) in probes) for ((probe, path) in attempts) {
                val decision = requireNotNull(mode.enroll(words, tool)).use {
                    it.observe(probe.strokePoints, tool)
                }
                val accepted = if (decision == HandwritingSignal.CONSISTENT) Outcome.FIRST else Outcome.REJECT
                result.add(result.enrolled, actor == owner, accepted, accepted, model.cost(path))
            }
        }
    }
    result.report(name, sigStat = true)
}

private fun development(data: Collection<Captures>) {
    fun window(samples: List<BehaviorSample>): WritingWindow {
        val turns = PenTurns()
        samples.forEach { turns.add(it.strokePoints) }
        return WritingWindow(samples.style(), turns.finish())
    }
    val size = HandwritingMode.CONTINUOUS_HANDWRITING.windowWords
    val subjects = data.map { it.enrollment.chunked(size).map(::window) to
        it.probes.chunked(size).map(::window).chunked(2) }
    val genuine = mutableListOf<Double>()
    val random = mutableListOf<Double>()
    for (profile in subjects) for (writer in subjects) for (trial in writer.second) {
        val cost = trial.maxOf { probe -> profile.first.map { it.motionCost(probe) }.sorted()[1] }
        (if (profile === writer) genuine else random).add(cost)
    }
    for (costs in listOf(genuine, random)) {
        costs.sort()
        println("Trials ${costs.size}, distance quantiles 0/10/25/50/75/90/100 " +
            listOf(0, 10, 25, 50, 75, 90, 100).joinToString(" ") {
                "%.4f".format(Locale.ROOT, costs[it * costs.lastIndex / 100])
            })
    }
}

private fun compareContinuous(subjects: Map<Int, Captures>): Boolean {
    val mode = HandwritingMode.CONTINUOUS_HANDWRITING
    val tool = HandwritingTool.STYLUS
    val size = 2 * mode.windowWords
    val trials = subjects.mapValues { (_, data) ->
        check(data.probes.size % size == 0 && data.probes.all { it.usable(BehaviorSource.STYLUS) })
        data.probes.chunked(size).map { it to orientations(it) }
    }
    val all = Comparison()
    val validation = Comparison()
    val unseen = subjects.keys.drop(12).toSet()
    for ((owner, data) in subjects) {
        val ref = orientations(data.enrollment)
        val words = data.enrollment.map { it.strokePoints }
        all.enrolled++
        if (owner in unseen) validation.enrolled++
        for ((actor, batches) in trials) for ((batch, histogram) in batches) {
            fun outcome(session: HandwritingProfile?): Outcome = requireNotNull(session).use {
                var retry = false
                for (word in batch) {
                    when (it.observe(word.strokePoints, tool)) {
                        HandwritingSignal.COLLECTING -> continue
                        HandwritingSignal.UNAVAILABLE -> error("Invalid PluColl input")
                        HandwritingSignal.RECHECK -> retry = true
                        HandwritingSignal.CONSISTENT -> return if (retry) Outcome.RETRY else Outcome.FIRST
                    }
                }
                Outcome.REJECT
            }
            val old = outcome(mode.enroll(words, tool))
            val current = outcome(mode.enrollWithPenTurns(words, tool))
            val cost = handwritingDistance(ref, histogram)
            all.add(owner, owner == actor, old, current, cost)
            if (owner in unseen && actor in unseen) validation.add(owner, owner == actor, old, current, cost)
        }
    }
    val firstControl = validation.report("Continuous, control writers only, first decision")
    val firstAll = all.report("Continuous, all, first decision")
    val retryControl = validation.report("Continuous, control writers only, with retry", retry = true)
    val retryAll = all.report("Continuous, all, with retry", retry = true)
    return firstControl && firstAll && retryControl && retryAll
}

fun main(args: Array<String>) {
    checkClassifier()
    val groups = readHandwriting()
    val continuous = requireNotNull(groups.remove(-1))
    if (args.single() == "development") {
        check(continuous.size == 12 && groups.isEmpty())
        development(continuous.values)
        return
    }
    check(args.single() == "parity" && continuous.size == 24 && groups.keys == (0..29).toSet())
    val passed = compareContinuous(continuous)
    compareFixed((0..19).map(groups::getValue), "Fixed, previous prompts")
    compareFixed((20..29).map(groups::getValue), "Fixed, new prompts")
    check(passed) { "A profile regressed" }
}
