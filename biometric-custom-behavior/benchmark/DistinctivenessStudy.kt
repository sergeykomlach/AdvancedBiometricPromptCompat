package dev.skomlach.biometric.compat.engine.internal.behavior

/** Assign roles from writer IDs alone before looking at any test outcomes. */
internal class DistinctivenessStudy(
    private val owner: Int,
    subjects: Map<Int, Captures>,
    imitationGroups: Set<Int>,
    private val fixed: Boolean,
    private val compact: Boolean = false
) {
    // Invert handwriting.imitation_group. Reserve every practiced writer for testing.
    private val reserved = imitationGroups.mapTo(mutableSetOf()) { (it - 1) / 2 }
    private val writers = subjects.keys.sorted()
    private val start = writers.indexOf(owner)
    private val comparison = (1 until writers.size).asSequence()
        .map { writers[(start + it) % writers.size] }
        .filter { it !in reserved }
        .take(minOf(64, (writers.size - 1) / 2))
        .toSet()
    private val background = comparison.mapNotNull { actor ->
        val required = if (fixed) BehaviorMatcher.REQUIRED else 2 * HandwritingMode.CONTINUOUS_HANDWRITING.windowWords
        val traces = subjects.getValue(actor).enrollment.asSequence()
            .mapNotNull { HandwritingProfile.capture(it.strokePoints)?.strokePoints }
            .take(required).toList()
        if (traces.size == required) FingerWritingBatch(actor, traces) else null
    }

    init {
        require(start >= 0 && owner !in comparison && comparison.none { it in reserved })
    }

    private val mode = if (fixed) HandwritingMode.HANDWRITING else HandwritingMode.CONTINUOUS_HANDWRITING
    val summary = if (compact) FingerPopulationProfile.calibrate(mode, background)?.let {
        // Test exactly the version a host can load. Do not consult background traces at inference.
        requireNotNull(FingerPopulationProfile.decode(it.encode()))
    } else null

    fun assess(samples: List<List<BehaviorPoint>>): String {
        if (compact) return (summary?.assess(mode, samples) ?: FingerPopulationFit.INSUFFICIENT_DATA).name
        val target = FingerWritingBatch(owner, samples)
        return if (fixed) FingerDistinctiveness.assessMark(target, background).name
            else FingerDistinctiveness.assessStyle(target, background).name
    }

    fun eligible(result: String?): Boolean = result == if (compact) FingerPopulationFit.UNCOMMON.name
        else FingerDistinctiveness.SEPARATED_IN_SAMPLE.name

    fun kind(actor: Int): String = when (actor) {
        owner -> "g"
        in comparison -> "c"
        else -> "r"
    }
}
