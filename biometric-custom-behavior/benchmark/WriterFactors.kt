package dev.skomlach.biometric.compat.engine.internal.behavior

import java.io.DataInputStream

// Paired local replay. Raw samples never leave the input pipe. Only selected slot
// numbers and the decisions for each fixed (profile, actor, attempt) are emitted.
private val mode = HandwritingMode.CONTINUOUS_HANDWRITING

private class Slot(val index: Int, val raw: List<BehaviorPoint>, val sample: BehaviorSample)

private fun capture(points: List<BehaviorPoint>): BehaviorSample? {
    val first = points.firstOrNull() ?: return null
    return HandwritingProfile.capture(points.map {
        it.copy(timestampMs = it.timestampMs - first.timestampMs, strokeId = it.strokeId - first.strokeId)
    })
}

private fun DataInputStream.slots(seen: MutableSet<Long>): List<Slot> {
    val count = readInt().also { require(it in 0..512) }
    return (0 until count).mapNotNull { index ->
        val size = readInt().also { require(it in 0..BehaviorSample.MAX_SIGNATURE_POINTS) }
        val points = List(size) {
            BehaviorPoint(readFloat(), readFloat(), readInt().toLong(), strokeId = readInt())
        }
        val sample = capture(points) ?: return@mapNotNull null
        if (seen.add(fingerprintBehaviorSample(sample))) Slot(index, points, sample) else null
    }
}

private fun downsample(sample: BehaviorSample): BehaviorSample? {
    val points = sample.strokePoints
    var last = 0L
    val reduced = points.filterIndexed { i, p ->
        val endpoint = i == 0 || i == points.lastIndex ||
            points[i - 1].strokeId != p.strokeId || points[i + 1].strokeId != p.strokeId
        val keep = endpoint || p.timestampMs - last >= 10
        if (keep) last = p.timestampMs
        keep
    }
    return HandwritingProfile.capture(reduced)
}

// Recut only adjacent slots from a single line. Never bridge discarded input,
// drop points, split a stroke or substitute later fragments for a failed cut.
private fun recut(slots: List<Slot>): List<BehaviorSample> {
    val result = slots.map { it.sample }.toMutableList()
    for (i in 0 until slots.lastIndex step 2) {
        val a = slots[i]
        val b = slots[i + 1]
        if (a.index + 1 != b.index || a.index / mode.windowWords != b.index / mode.windowWords) continue
        val points = a.raw + b.raw
        val split = (1 until points.size).filter {
            points[it].strokeId > points[it - 1].strokeId
        }.maxByOrNull { points[it].timestampMs - points[it - 1].timestampMs } ?: continue
        if (split == a.raw.size) continue
        val left = capture(points.subList(0, split)) ?: continue
        val right = capture(points.subList(split, points.size)) ?: continue
        result[i] = left
        result[i + 1] = right
    }
    return result
}

private fun window(words: List<BehaviorSample?>): WritingWindow? {
    val samples = words.filterNotNull()
    if (samples.size != mode.windowWords) return null
    val turns = PenTurns()
    samples.forEach { turns.add(it.strokePoints) }
    return turns.window(samples.style())
}

private class Replay(val refs: List<WritingWindow>, val attempts: List<List<List<WritingWindow?>>>)

private fun decide(refs: List<WritingWindow>, pair: List<WritingWindow?>): Char {
    if (pair.any { it == null }) return '-'
    val evidence = ContinuousEvidence(refs)
    check(evidence.prepare())
    var result = evidence.observe(checkNotNull(pair[0]))
    if (result == HandwritingSignal.COLLECTING) result = evidence.observe(checkNotNull(pair[1]))
    evidence.clear()
    return when (result) {
        HandwritingSignal.CONSISTENT -> '1'
        HandwritingSignal.RECHECK -> '0'
        else -> error("Incomplete decision")
    }
}

fun main(args: Array<String>) {
    val controls = when (args.single()) {
        "factors" -> true
        "baseline" -> false
        else -> error("Unsupported protocol")
    }
    val input = DataInputStream(System.`in`.buffered())
    val writers = linkedMapOf<Int, Replay>()
    val count = input.readInt().also { require(it in 1..512) }
    var changed = 0
    repeat(count) {
        val owner = input.readInt()
        require(owner !in writers)
        val seen = mutableSetOf<Long>()
        val refs = input.slots(seen).take(mode.enrollmentWords)
        val probes = input.slots(seen)
        val enrolled = mode.enrollWithPenTurns(refs.map { it.sample.strokePoints }, HandwritingTool.STYLUS)
        val references = enrolled?.use {
            refs.chunked(mode.windowWords).map { chunk ->
                println("E $owner " + chunk.joinToString(" ") { it.index.toString() })
                checkNotNull(window(chunk.map { it.sample }))
            }
        }.orEmpty()
        val attempts = probes.chunked(2 * mode.windowWords).filter { it.size == 2 * mode.windowWords }.map { attempt ->
            val views = attempt.chunked(mode.windowWords).map { chunk ->
                println("P $owner " + chunk.joinToString(" ") { it.index.toString() })
                val original = chunk.map { it.sample }
                if (!controls) return@map listOf(window(original))
                val segmented = recut(chunk)
                changed += original.indices.count { original[it] !== segmented[it] } / 2
                val scaled = original.map { sample ->
                    sample.strokePoints.map { it.copy(x = it.x * 2, y = it.y * 2) }
                }
                listOf(
                    window(original),
                    window(segmented),
                    window(scaled.map { HandwritingProfile.capture(it) }),
                    window(original.map(::downsample)),
                    window(scaled.map { points ->
                        HandwritingProfile.capture(points.map { it.copy(x = it.x / 2, y = it.y / 2) })
                    })
                )
            }
            views.first().indices.map { column -> views.map { it[column] } }
        }
        writers[owner] = Replay(references, attempts)
    }
    require(input.read() == -1)
    for ((owner, profile) in writers) {
        if (profile.refs.isEmpty()) continue
        for ((actor, other) in writers) other.attempts.forEachIndexed { index, views ->
            println("T $owner $actor $index " + views.map { decide(profile.refs, it) }.joinToString(""))
        }
    }
    println("end $changed")
}
