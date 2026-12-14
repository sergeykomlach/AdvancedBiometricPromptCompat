package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

internal fun EffectiveTensorFlowFaceConfig.canTuneFaceTf(enrolling: Boolean, trusted: Boolean): Boolean =
    !enrolling && trusted && base.allowAdaptiveDeviceTuning &&
        recognitionBackendPreference == TensorFlowBackendPreference.AUTO &&
        antiSpoofingBackendPreference == TensorFlowBackendPreference.AUTO &&
        antiSpoofingEnabled && antiSpoofingOnAuthentication && antiSpoofingMode != AntiSpoofingMode.OFF

/**
 * One decision per capture, on the serial face worker. Only normal, complete pairs
 * train AUTO. Never run an extra inference or wait for GPU compilation / disk.
 */
internal class FaceTfAutoSession(snapshot: LongArray?, private val gpuReady: Boolean) {
    private val cpu = ArrayDeque<Long>()
    private val gpu = ArrayDeque<Long>()
    private var consecutive = 0
    private var previous: TfBackend? = null
    private var firstCpuAfterGpu = 0L
    private var firstGpuAfterCpu = 0L
    private var trial = 0
    private var firstPair = 0L
    private var observed = 0
    private val canLearn = snapshot != null
    private var probing = false
    val backend: TfBackend

    init {
        if (snapshot != null && snapshot.size >= HEADER) {
            val count = snapshot[0]
            if (count in 0L..CAPACITY.toLong() &&
                snapshot.size - HEADER - count in 0L..CAPACITY.toLong() &&
                snapshot[1] in 1L..SLOW_REFRESH.toLong() &&
                snapshot[2] in 0L..1L &&
                snapshot[3] in 0L..MAX_NS && snapshot[4] in 0L..MAX_NS &&
                snapshot[5] in -(MIN_PAIRS - 1L) until MIN_PAIRS.toLong() &&
                (snapshot[5] == 0L || (count >= MIN_PAIRS && snapshot.size - HEADER - count >= MIN_PAIRS)) &&
                (HEADER until snapshot.size).all { snapshot[it] in 1..MAX_NS }
            ) {
                consecutive = snapshot[1].toInt()
                previous = if (snapshot[2] == 0L) TfBackend.CPU else TfBackend.GPU
                firstCpuAfterGpu = snapshot[3]
                firstGpuAfterCpu = snapshot[4]
                trial = snapshot[5].toInt()
                for (i in HEADER until snapshot.size) {
                    if (i - HEADER < count) cpu.addLast(snapshot[i]) else gpu.addLast(snapshot[i])
                }
            }
        }
        // Train in runs. Alternating after every short capture repeatedly pays the switch cost.
        backend = when {
            !gpuReady || cpu.size < MIN_PAIRS -> TfBackend.CPU
            gpu.size < MIN_PAIRS -> TfBackend.GPU
            trial != 0 -> if (trial < 0) TfBackend.CPU else TfBackend.GPU
            else -> choose(Stats(cpu), Stats(gpu))
        }
    }

    private fun choose(c: Stats, g: Stats): TfBackend {
        val preferred = if (g.beats(c)) TfBackend.GPU else TfBackend.CPU
        val costly = firstCpuAfterGpu > FRAME_BUDGET_NS || firstGpuAfterCpu > FRAME_BUDGET_NS
        val interval = when {
            // Recheck a median win vetoed by a short-lived tail before it goes stale.
            preferred == TfBackend.CPU && g.fasterThan(c) ->
                if (costly || g.late > 0) REFRESH else REFRESH / 2
            costly -> SLOW_REFRESH
            else -> REFRESH
        }
        if (previous != preferred || consecutive < interval) return preferred
        probing = true
        return if (preferred == TfBackend.CPU) TfBackend.GPU else TfBackend.CPU
    }

    private class Stats(values: Collection<Long>) {
        private val count = values.size
        private val median: Long
        private val p95: Long
        val late = values.count { it > FRAME_BUDGET_NS }

        init {
            val sorted = values.sorted()
            median = (sorted[(count - 1) / 2] + sorted[count / 2]) / 2
            p95 = sorted[count - 1 - count / 20]
        }

        fun fasterThan(other: Stats) = median * 100 < other.median * 95

        fun beats(other: Stats) = fasterThan(other) && p95 * 100 <= other.p95 * 105 &&
            late * other.count <= other.late * count
    }

    fun observe(frame: FaceTfFrameTiming) {
        if (!canLearn || frame.backend != backend || observed >= SESSION_LIMIT) return
        val duration = frame.pairNs ?: return
        if (duration !in 1..MAX_NS) return
        if (firstPair == 0L) {
            firstPair = duration
            return
        }
        val samples = if (backend == TfBackend.CPU) cpu else gpu
        if (samples.size == CAPACITY) samples.removeFirst()
        samples.addLast(duration)
        observed++
    }

    /** Header: CPU count, run length, last mode, two switch latencies, trial pairs (CPU negative). */
    fun snapshot(): LongArray? {
        if (observed == 0) return null
        val onCpu = backend == TfBackend.CPU
        val switched = previous != null && backend != previous
        val run = if (switched) 1 else (consecutive + 1).coerceAtMost(SLOW_REFRESH)
        var nextTrial = trial
        if ((probing && observed >= MIN_PROBE_PAIRS) || trial < 0 || (trial > 0 && gpuReady)) {
            val samples = if (onCpu) cpu else gpu
            // Retain the old baseline until a full replacement is available. Abort a
            // deteriorating trial early instead of forcing more slow captures.
            val recent = kotlin.math.abs(trial) + observed
            val fresh = Stats(samples.takeLast(recent))
            val promising = if (onCpu) !Stats(gpu).beats(fresh) else fresh.beats(Stats(cpu))
            nextTrial = when {
                recent >= MIN_PAIRS -> {
                    while (samples.size > recent) samples.removeFirst()
                    0
                }
                !promising -> 0
                onCpu -> -recent
                else -> recent
            }
        }
        return longArrayOf(
            cpu.size.toLong(), run.toLong(), if (onCpu) 0L else 1L,
            if (switched && onCpu && gpuReady) firstPair else firstCpuAfterGpu,
            if (switched && !onCpu) firstPair else firstGpuAfterCpu,
            nextTrial.toLong()
        ) + cpu + gpu
    }

    private companion object {
        const val HEADER = 6
        const val CAPACITY = 36
        const val MIN_PAIRS = 20
        const val MIN_PROBE_PAIRS = 3
        const val SESSION_LIMIT = 12
        const val REFRESH = 16
        const val SLOW_REFRESH = 48
        const val FRAME_BUDGET_NS = 100_000_000L
        const val MAX_NS = 30_000_000_000L
    }
}

/** Includes queueing, input conversion and readback. No scores, images or identity. */
internal class FaceTfFrameTiming(val backend: TfBackend) {
    private var recognitionNs = 0L
    private var livenessNs = 0L

    fun recognition(actual: TfBackend?, nanos: Long) {
        recognitionNs = if (actual == backend) nanos else 0L
    }

    fun liveness(actual: TfBackend?, nanos: Long) {
        livenessNs = if (actual == backend) nanos else 0L
    }

    val pairNs: Long?
        get() = if (recognitionNs > 0 && livenessNs > 0) recognitionNs + livenessNs else null
}
