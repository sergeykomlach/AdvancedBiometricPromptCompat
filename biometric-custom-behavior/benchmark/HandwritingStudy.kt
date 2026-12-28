package dev.skomlach.biometric.compat.engine.internal.behavior

/** Local paired comparison. One fixed profile per (writer, prompt), one continuous profile per writer. */
internal class Captures {
    val enrollment = mutableListOf<BehaviorSample>()
    val laterEnrollment = mutableListOf<BehaviorSample>()
    val probes = mutableListOf<BehaviorSample>()
    val imitations = mutableListOf<BehaviorSample>()

    fun references(source: BehaviorSource): List<BehaviorSample> {
        var refs = emptyList<BehaviorSample>()
        for (sample in enrollment) {
            if (sample.usable(source)) refs = BehaviorMatcher.nextEnrollment(refs, sample, source) ?: refs
            if (refs.size == BehaviorMatcher.REQUIRED) break
        }
        return refs
    }
}

private class Pairs {
    var eligible = 0
    var skipped = 0
    var before = 0
    var after = 0

    fun add(old: Boolean, new: Boolean) {
        eligible++
        if (old) before++
        if (new) after++
    }

    fun report(name: String) =
        println("$name matches $before -> $after / $eligible, ineligible $skipped")
}

internal fun List<BehaviorSample>.style(): DoubleArray =
    WordWindow().also { window -> forEach { window.add(it) } }.finish()

private fun evaluate(groups: Collection<Map<Int, Captures>>, tool: HandwritingTool, mode: HandwritingMode): Boolean {
    val source = if (tool == HandwritingTool.FINGER) BehaviorSource.FINGER else BehaviorSource.STYLUS
    val continuous = mode == HandwritingMode.CONTINUOUS_HANDWRITING
    val genuine = Pairs()
    val random = Pairs()
    val imitation = Pairs()
    var enrolled = 0
    var improved = 0
    var worse = 0
    var increasedRandom = 0
    var increasedImitation = 0
    var legacyOnly = 0
    for (subjects in groups) for ((owner, data) in subjects) {
        val refs = if (continuous) data.enrollment else data.references(source)
        if (refs.size != mode.enrollmentWords) continue
        val words = refs.map { it.strokePoints }
        val profile = mode.enroll(words, tool)
        if (profile == null) {
            if (!continuous) legacyOnly++
            continue
        }
        enrolled++
        val baseline = if (continuous) refs.chunked(mode.windowWords).map { it.style() } else emptyList()
        fun compare(probes: List<BehaviorSample>, counter: Pairs) {
            val trialSize = if (continuous) mode.windowWords * 2 else 1
            for (batch in probes.chunked(trialSize)) {
                if (batch.size != trialSize || batch.any { !it.usable(source) }) {
                    counter.skipped++
                    continue
                }
                // Independent trials must not share history or partially filled windows.
                val signal = requireNotNull(mode.enroll(words, tool)).use { session ->
                    var last = HandwritingSignal.COLLECTING
                    for (word in batch) {
                        last = session.observe(word.strokePoints, tool)
                        if (last == HandwritingSignal.CONSISTENT || last == HandwritingSignal.UNAVAILABLE) break
                    }
                    last
                }
                val old = if (continuous) {
                    batch.chunked(mode.windowWords).any { window ->
                        val style = window.style()
                        baseline.all { handwritingDistance(it, style) <= 0.55 }
                    }
                } else {
                    val sample = batch.single()
                    BehaviorMatcher.matches(BehaviorMatcher.score(refs, sample, source), sample, source)
                }
                counter.add(old, signal == HandwritingSignal.CONSISTENT)
            }
        }
        val g = genuine.after - genuine.before
        val r = random.after - random.before
        val i = imitation.after - imitation.before
        compare(data.probes, genuine)
        compare(data.imitations, imitation)
        for ((other, captures) in subjects) if (owner != other) compare(captures.probes, random)
        profile.close()
        if (genuine.after - genuine.before > g) improved++
        if (genuine.after - genuine.before < g) worse++
        if (random.after - random.before > r) increasedRandom++
        if (imitation.after - imitation.before > i) increasedImitation++
    }
    println("$mode enrolled $enrolled / ${groups.sumOf { it.size }}, legacy only $legacyOnly")
    genuine.report("Genuine")
    random.report("Random")
    imitation.report("Imitation")
    println("Profiles improved $improved, worse $worse, higher random $increasedRandom, higher imitation $increasedImitation")
    check(enrolled > 0 && genuine.eligible > 0 && random.eligible > 0)
    return increasedRandom == 0 && increasedImitation == 0 && worse == 0 && legacyOnly == 0
}

internal fun readHandwriting(): MutableMap<Int, MutableMap<Int, Captures>> {
    val groups = mutableMapOf<Int, MutableMap<Int, Captures>>()
    val input = System.`in`.bufferedReader()
    while (true) {
        val line = checkNotNull(input.readLine()) { "Incomplete corpus" }
        if (line == "end") break
        val fields = line.split(' ')
        val owner = fields[0].toInt()
        val prompt = fields[1].toInt()
        val stride = fields[3].toInt()
        require(stride in 4..6 && (fields.size - 4) % stride == 0)
        val points = List((fields.size - 4) / stride) { index ->
            val offset = 4 + index * stride
            BehaviorPoint(fields[offset].toFloat(), fields[offset + 1].toFloat(), fields[offset + 2].toLong(),
                if (stride >= 5) fields[offset + 4].toFloat() else null,
                if (stride == 6) fields[offset + 5].toFloat() else null, fields[offset + 3].toInt())
        }
        val subject = groups.getOrPut(prompt) { mutableMapOf() }.getOrPut(owner) { Captures() }
        val sample = BehaviorSample(BehaviorMode.SIGNATURE, null, emptyList(), emptyList(), points)
        when (fields[2]) {
            "ref" -> subject.enrollment += sample
            "later" -> subject.laterEnrollment += sample
            "probe" -> subject.probes += sample
            "imitation" -> subject.imitations += sample
            else -> error("Unknown trial")
        }
    }
    return groups
}

fun main(args: Array<String>) {
    val tool = if (args.single() == "mobisig") HandwritingTool.FINGER else HandwritingTool.STYLUS
    val groups = readHandwriting()
    val continuous = groups.remove(-1)
    val passed = continuous == null ||
        evaluate(listOf(continuous), tool, HandwritingMode.CONTINUOUS_HANDWRITING)
    check(evaluate(groups.values, tool, HandwritingMode.HANDWRITING) && passed)
}
