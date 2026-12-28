package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

internal const val GROUPS = 4
internal enum class Kind { GENUINE, IMPOSTOR, IMITATION }
internal class Trial(val kind: Kind, val accepted: Boolean, val x: DoubleArray)

internal fun subjectSplit(subjects: Set<Int>): Map<Int, Int> =
    subjects.sorted().shuffled(Random(57)).mapIndexed { index, id -> id to index % GROUPS }.toMap()

// Distances to the enrollment samples only. Neither subject IDs nor absolute event times are features.
internal fun features(refs: List<BehaviorSample>, sample: BehaviorSample, score: Float): DoubleArray {
    val values = mutableListOf(score.toDouble())
    fun summarize(distances: List<Double>) {
        values += distances.min()
        values += distances.average()
    }
    if (sample.mode == BehaviorMode.TYPING) {
        fun dwell(s: BehaviorSample) = s.keyUpTimesMs.zip(s.keyDownTimesMs) { up, down -> up - down }
        fun interval(s: BehaviorSample) = s.keyDownTimesMs.zipWithNext { a, b -> b - a }
        fun distance(a: List<Long>, b: List<Long>) =
            a.zip(b) { x, y -> abs(x - y).toDouble() / maxOf(1L, x + y) }.average()
        val holds = dwell(sample)
        val steps = interval(sample)
        summarize(refs.map { distance(dwell(it), holds) })
        summarize(refs.map { distance(interval(it), steps) })
    } else {
        values += BehaviorFeatures.signatureDistances(refs, sample)
    }
    return values.toDoubleArray().also { require(it.all(Double::isFinite)) }
}

/** Class-balanced logistic regression. Fit the scaler and weights exclusively on training pairs. */
private fun train(rows: List<Trial>): (Trial) -> Double {
    val positives = rows.count { it.kind == Kind.GENUINE }
    val negatives = rows.size - positives
    require(positives > 0 && negatives > 0 && rows.none { it.kind == Kind.IMITATION })
    val size = rows.first().x.size
    val mean = DoubleArray(size) { i -> rows.sumOf { it.x[i] } / rows.size }
    val scale = DoubleArray(size) { i ->
        sqrt(rows.sumOf {
            val d = it.x[i] - mean[i]
            d * d
        } / rows.size).coerceAtLeast(1e-6)
    }
    fun normalize(row: Trial) = DoubleArray(size) { i -> (row.x[i] - mean[i]) / scale[i] }
    val inputs = rows.map(::normalize)
    val weights = DoubleArray(size)
    var bias = 0.0
    fun rank(x: DoubleArray) = bias + weights.indices.sumOf { i -> weights[i] * x[i] }
    repeat(200) {
        val gradient = DoubleArray(size)
        var offset = 0.0
        for (j in rows.indices) {
            val probability = 1.0 / (1.0 + exp(-rank(inputs[j])))
            val error = if (rows[j].kind == Kind.GENUINE) (probability - 1) / positives else probability / negatives
            offset += error
            for (i in weights.indices) gradient[i] += error * inputs[j][i]
        }
        for (i in weights.indices) weights[i] -= 0.1 * (gradient[i] / 2 + 0.01 * weights[i])
        bias -= 0.1 * offset / 2
    }
    return { row -> rank(normalize(row)) }
}

// At most 1% empirical zero-effort matches on validation, with a strict comparison for ties.
internal fun cutoff(scores: List<Double>): Double {
    require(scores.isNotEmpty() && scores.all(Double::isFinite))
    return scores.sortedDescending()[scores.size / 100]
}

internal fun compareModels(groups: List<List<Trial>>) {
    println("Held-out errors (production / recalibrated score / logistic)")
    for (test in groups.indices.reversed()) {
        val validation = (test + GROUPS - 1) % GROUPS
        val training = groups.filterIndexed { i, _ -> i != test && i != validation }.flatten()
            .filter { it.kind != Kind.IMITATION }
        val rank = train(training)
        val impostors = groups[validation].filter { it.kind == Kind.IMPOSTOR }
        val scoreCutoff = cutoff(impostors.map { it.x.first() })
        val learnedCutoff = cutoff(impostors.map(rank))
        println("Group $test, validation impostors ${impostors.size}")
        for (kind in Kind.entries) {
            val rows = groups[test].filter { it.kind == kind }
            if (rows.isEmpty()) continue
            val expected = kind == Kind.GENUINE
            val current = rows.count { it.accepted != expected }
            val adjusted = rows.count { (it.x.first() > scoreCutoff) != expected }
            val candidate = rows.count { (rank(it) > learnedCutoff) != expected }
            println("$kind n=${rows.size} errors=$current/$adjusted/$candidate")
        }
    }
}
