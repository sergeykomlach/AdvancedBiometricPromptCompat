package dev.skomlach.biometric.compat.engine.internal.behavior

import dev.skomlach.biometric.compat.engine.internal.behavior.ContinuousTypingProfile.Companion.ENROLL
import dev.skomlach.biometric.compat.engine.internal.behavior.ContinuousTypingProfile.Companion.KEYS
import dev.skomlach.biometric.compat.engine.internal.behavior.ContinuousTypingProfile.Companion.SHORT_ENROLL
import dev.skomlach.biometric.compat.engine.internal.behavior.ContinuousTypingProfile.Companion.VERIFY

private class Window(val index: Int, val down: LongArray, val up: LongArray, val moments: DoubleArray) {
    fun feed(profile: ContinuousTypingProfile) = profile.add(down, up)
}

private class Sessions {
    val first = mutableListOf<Window?>()
    val last = mutableListOf<Window?>()
}

private class Trial(val reference: List<Window>, val probes: List<List<Window>>) {
    private fun mean(group: List<Window>) = DoubleArray(group.first().moments.size) { i ->
        group.sumOf { it.moments[i] / group.size }
    }

    val baseline = mean(reference)
    val averages = probes.map(::mean)
}

private fun enroll(reference: List<Window>, sequential: Boolean): ContinuousTypingProfile {
    val size = if (sequential) SHORT_ENROLL else ENROLL
    val profile = ContinuousTypingProfile(sequential)
    for (i in 0 until size) {
        val signal = reference[i].feed(profile)
        check(signal == if (i == size - 1) ContinuousTypingSignal.BASELINE_READY else null)
    }
    return profile
}

private class Counts(capture: Boolean = false) {
    val decisions = if (capture) StringBuilder() else null
    var genuine = 0
    var other = 0
    var rejected = 0
    var accepted = 0
    var early = 0

    fun observe(own: Boolean, result: ContinuousTypingSignal, index: Int) {
        val match = result == ContinuousTypingSignal.CONSISTENT
        decisions?.append(if (match) '1' else '0')
        check(if (match) index == VERIFY - 1 else result == ContinuousTypingSignal.RECHECK)
        if (own) {
            genuine++
            if (!match) rejected++
            if (index < VERIFY - 1) early++
        } else {
            other++
            if (match) accepted++
        }
    }

    fun merge(counts: Counts) {
        genuine += counts.genuine
        other += counts.other
        rejected += counts.rejected
        accepted += counts.accepted
        early += counts.early
    }

    override fun toString() = "FRR $rejected/$genuine FAR $accepted/$other early genuine rechecks $early"
}

private fun measure(owner: Trial, writers: List<Trial>, sequential: Boolean, capture: Boolean): Counts {
    val counts = Counts(capture)
    for (writer in writers) {
        val profile = enroll(owner.reference, sequential)
        for (probe in writer.probes) {
            val signals = probe.map { it.feed(profile) }
            val decision = signals.indices.single { signals[it] != null }
            counts.observe(writer === owner, checkNotNull(signals[decision]), decision)
        }
        profile.clear()
    }
    return counts
}

private fun compare(name: String, sessions: List<Sessions>, within: Boolean, uninterrupted: Boolean, mode: String?) {
    val export = mode != null
    fun usable(blocks: List<Window?>) =
        (if (uninterrupted) blocks.takeWhile { it != null } else blocks).filterNotNull()
    val writers = sessions.mapNotNull {
        val later = usable(it.last)
        val reference = if (within) later.take(ENROLL) else usable(it.first).take(ENROLL)
        // Skip the same enrollment region even when the candidate only needs half of it.
        val probes = later.drop(if (within) ENROLL else 0).chunked(VERIFY).filter { probe -> probe.size == VERIFY }
        if (reference.size == ENROLL && probes.isNotEmpty()) Trial(reference, probes) else null
    }
    if (!export) println("$name paired owners ${writers.size}/${sessions.size}")
    if (writers.size < 2) {
        check(uninterrupted) { "Insufficient paired comparisons" }
        return
    }
    val original = Counts()
    val candidate = Counts()
    var lower = 0
    var higher = 0
    var farUp = 0
    for (owner in writers) {
        val before = measure(owner, writers, sequential = false, capture = mode == "--scores")
        val after = measure(owner, writers, sequential = true, capture = mode == "--scores")
        check(before.genuine == after.genuine && before.other == after.other)
        if (export) {
            // Trial indices into the private input stream. Never send timings or writer labels back.
            val indices = (owner.reference + owner.probes.flatten()).joinToString(" ") { it.index.toString() }
            println("$name ${before.rejected} ${before.accepted} ${after.rejected} ${after.accepted} $indices")
            if (mode == "--scores") {
                val distances = writers.flatMap { writer ->
                    writer.averages.map { ContinuousTypingProfile.distance(owner.baseline, it) }
                }
                println("scores ${distances.joinToString(" ")}")
                println("matches ${before.decisions} ${after.decisions}")
            }
            continue
        }
        if (after.rejected < before.rejected) lower++
        if (after.rejected > before.rejected) higher++
        if (after.accepted > before.accepted) farUp++
        original.merge(before)
        candidate.merge(after)
    }
    if (export) return
    println("original $original")
    println("sequential $candidate")
    println("lower FRR $lower higher FRR $higher higher FAR $farUp")
    println("lower pooled FRR without any owner FAR increase: ${candidate.rejected < original.rejected && farUp == 0}")
}

// This separate acquisition check includes missing and invalid windows. Never silently resume.
private fun firstSignal(writers: List<Sessions>, sequential: Boolean) {
    var enrolled = 0
    var decisions = 0
    var consistent = 0
    var presses = 0
    for (writer in writers) {
        val profile = ContinuousTypingProfile(sequential)
        for ((i, block) in writer.last.withIndex()) {
            if (block == null) break
            when (val signal = block.feed(profile)) {
                null -> continue
                ContinuousTypingSignal.BASELINE_READY -> enrolled++
                ContinuousTypingSignal.CONSISTENT, ContinuousTypingSignal.RECHECK -> {
                    decisions++
                    if (signal == ContinuousTypingSignal.CONSISTENT) consistent++
                    presses += (i + 1) * KEYS
                    break
                }
                ContinuousTypingSignal.UNAVAILABLE -> break
                else -> error("Unexpected signal")
            }
        }
        profile.clear()
    }
    println("sequential=$sequential enrolled $enrolled first decisions $decisions/${writers.size} " +
        "consistent $consistent total presses at decision $presses")
}

/** Local pipe of anonymous timing blocks from sequential_typing.py. No model fitting or raw output. */
fun main(args: Array<String>) {
    require(args.isEmpty() || args.size == 1 && args[0] in setOf("--windows", "--pairs", "--scores"))
    val export = args.isNotEmpty()
    val writers = mutableMapOf<Int, Sessions>()
    var blocks = 0
    var invalid = 0
    System.`in`.bufferedReader().forEachLine { line ->
        val row = line.split(' ')
        require(row.size == 2 + KEYS * 2 && row[1] in listOf("1", "2"))
        val writer = writers.getOrPut(row[0].toInt()) { Sessions() }
        val session = if (row[1] == "1") writer.first else writer.last
        val down = LongArray(KEYS) { row[it + 2].toLong() }
        val up = LongArray(KEYS) { row[it + KEYS + 2].toLong() }
        blocks++
        val moments = ContinuousTypingProfile.features(down, up)
        if (moments == null) {
            invalid++
            session.add(null)
        } else session.add(Window(blocks - 1, down, up, moments))
    }
    val all = writers.values.toList()
    if (export) {
        val valid = all.flatMap { it.first + it.last }.filterNotNull().map { it.index }.sorted()
        println("windows ${ContinuousTypingProfile.WINDOW_MS} $blocks ${valid.joinToString(" ")}")
        if (args[0] == "--windows") return
    } else println("blocks $blocks invalid $invalid")
    val paired = all.filter { it.first.isNotEmpty() }
    for (live in listOf(false, true)) {
        val protocol = if (live) "uninterrupted" else "usable"
        compare("$protocol within", all, within = true, uninterrupted = live, mode = args.singleOrNull())
        compare("$protocol between", paired, within = false, uninterrupted = live, mode = args.singleOrNull())
    }
    if (!export) {
        firstSignal(all, false)
        firstSignal(all, true)
    }
}
