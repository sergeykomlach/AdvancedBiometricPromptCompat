package dev.skomlach.biometric.compat.engine.internal.behavior

// Private pipe only. Export unordered windows, never paths, words or real writer IDs.
fun main(args: Array<String>) {
    val temporal = args.single().endsWith("-temporal")
    val action = args.single().removeSuffix("-temporal")
    if (action == "score") {
        compareWriters(temporal)
        return
    }
    val mode = HandwritingMode.CONTINUOUS_HANDWRITING
    require(action in setOf("train", "test"))
    val training = action == "train"
    val groups = readHandwriting()
    for ((writer, captures) in groups.values.single()) {
        val seen = mutableSetOf<Long>()
        var rejected = 0
        fun usable(samples: List<BehaviorSample>) = samples.mapNotNull {
            val sample = HandwritingProfile.capture(it.strokePoints)
            if (sample == null || !seen.add(fingerprintBehaviorSample(sample))) {
                rejected++
                null
            } else sample
        }
        fun emit(samples: List<BehaviorSample>, role: String) {
            for (chunk in samples.chunked(mode.windowWords)) {
                val turns = PenTurns(withSpeed = !temporal, temporal = temporal)
                chunk.forEach { turns.add(it.strokePoints) }
                val window = turns.window(chunk.style())
                // Preserve the original Double precision for the statistical matcher.
                val tail = if (temporal) checkNotNull(window.dynamics).map { it.toDouble() }
                    else checkNotNull(window.speeds).asList()
                val values = window.style + checkNotNull(window.directions) + tail
                println("$writer $role " + values.joinToString(" "))
            }
        }
        val refs = usable(captures.enrollment)
        val probes = usable(captures.probes)
        if (training) {
            emit(refs.take(refs.size / mode.windowWords * mode.windowWords), "train")
        } else {
            val words = refs.take(mode.enrollmentWords).map { it.strokePoints }
            mode.enrollWithPenTurns(words, HandwritingTool.STYLUS)?.use {
                emit(refs.take(mode.enrollmentWords), "ref")
            }
            val size = mode.windowWords * 2
            emit(probes.take(probes.size / size * size), "probe")
        }
        println("$writer excluded $rejected")
    }
    println("end")
}

private class Windows {
    val refs = mutableListOf<WritingWindow>()
    val probes = mutableListOf<WritingWindow>()
}

private fun compareWriters(temporal: Boolean) {
    val width = if (temporal) 144 + WriterEmbedding.TEMPORAL_INPUT_SIZE else WriterEmbedding.INPUT_SIZE
    val vectors = mutableMapOf<List<Float>, FloatArray>()
    val writers = mutableMapOf<Int, Windows>()
    val reader = System.`in`.bufferedReader()
    while (true) {
        val row = checkNotNull(reader.readLine())
        if (row == "end") break
        val fields = row.split(' ')
        val owner = writers.getOrPut(fields[0].toInt()) { Windows() }
        val values = fields.drop(2).map(String::toDouble)
        check(values.size == 8 + width + WriterEmbedding.OUTPUT_SIZE && values.all { it.isFinite() })
        val window = WritingWindow(values.take(8).toDoubleArray(), values.subList(8, 152).toDoubleArray())
        val tail = values.subList(152, 8 + width)
        if (temporal) window.dynamics = tail.map(Double::toFloat).toFloatArray()
        else window.speeds = tail.toDoubleArray()
        val key = checkNotNull(if (temporal) window.dynamics else window.features()).toList()
        val embedding = values.takeLast(WriterEmbedding.OUTPUT_SIZE).map(Double::toFloat).toFloatArray()
        val previous = vectors.put(key, embedding)
        check(previous == null || previous.contentEquals(embedding))
        when (fields[1]) {
            "ref" -> owner.refs += window
            "probe" -> owner.probes += window
            else -> error("Unknown window")
        }
    }
    val lookup = { input: FloatArray -> vectors.getValue(input.toList()) }
    val model = if (temporal) WriterEmbedding.temporal(lookup) else WriterEmbedding(lookup)
    for ((owner, profile) in writers) {
        if (profile.refs.isEmpty()) continue
        check(profile.refs.size == BehaviorMatcher.REQUIRED)
        for ((actor, writer) in writers) for (pair in writer.probes.chunked(2)) {
            check(pair.size == 2)
            fun decision(encoder: WriterEmbedding?): Pair<Boolean, Boolean> {
                val attempt = ContinuousEvidence(profile.refs, encoder)
                check(attempt.prepare())
                var result = attempt.observe(pair.first())
                if (result == HandwritingSignal.COLLECTING) result = attempt.observe(pair.last())
                check(result == HandwritingSignal.CONSISTENT || result == HandwritingSignal.RECHECK)
                val recovery = attempt.proposedRecovery
                check(!recovery || result == HandwritingSignal.RECHECK)
                attempt.clear()
                return (result == HandwritingSignal.CONSISTENT) to recovery
            }
            val (original, _) = decision(null)
            val (observed, recovery) = decision(model)
            check(original == observed) { "The study encoder changed a terminal match" }
            println("$owner $actor $original ${observed || recovery}")
        }
    }
    println("end")
}
