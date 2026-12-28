package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** A session-scoped risk signal. No value authenticates the user or refreshes a primary session. */
enum class ContinuousTypingSignal {
    READY, BASELINE_READY, CONSISTENT, RECHECK, UNAVAILABLE
}

/** Experimental evidence only. LOW never grants access or overrides a failed check. */
enum class BehaviorRiskLevel { LOW, UNCERTAIN, ELEVATED }

/** The reference is frozen until clear(). Every decision uses a disjoint group of windows. */
internal class ContinuousTypingProfile(sequential: Boolean = false) {
    private val evidence = if (sequential) SequentialEvidence() else null
    private val reference = DoubleArray(SIZE)
    private val batch = DoubleArray(SIZE)
    private val fingerprints = LinkedHashSet<Int>()
    private val enrollment = ArrayList<DoubleArray>(ENROLL)
    private var personal: PersonalTypingRisk? = null
    private var previous: DoubleArray? = null
    private var trusted: TrustedTypingProfile? = null
    private var offered = false
    val active get() = trusted?.active != false
    var personalRisk: BehaviorRiskLevel? = null
        get() = if (active) field else null
        private set
    private var windows = 0
    private var enrolled = false

    fun clear() {
        trusted = null
        offered = false
        discardEnrollment()
        personal?.clear()
        personal = null
        previous?.fill(0.0)
        previous = null
        personalRisk = null
        reference.fill(0.0)
        batch.fill(0.0)
        evidence?.clear()
        fingerprints.clear()
        enrolled = false
        windows = 0
    }

    fun add(down: LongArray, up: LongArray): ContinuousTypingSignal? {
        personalRisk = null
        val vector = features(down, up) ?: return ContinuousTypingSignal.UNAVAILABLE
        try {
            if (!remember(vector)) return ContinuousTypingSignal.UNAVAILABLE
            evidence?.record(down, up, enrolled)
            return advance(vector)
        } finally {
            vector.fill(0.0)
        }
    }

    /** The original offline study supplies moments only. They cannot stand in for timing histograms. */
    fun add(features: DoubleArray): ContinuousTypingSignal? {
        personalRisk = null
        if (evidence != null || !remember(features)) return ContinuousTypingSignal.UNAVAILABLE
        return advance(features)
    }

    private fun remember(features: DoubleArray): Boolean {
        if (trusted?.allows(features.contentHashCode()) == false) return false
        if (features.size != SIZE || !features.all(Double::isFinite) ||
            !fingerprints.add(features.contentHashCode())
        ) return false
        if (fingerprints.size > 64) fingerprints.remove(fingerprints.first())
        return true
    }

    fun acceptsDevice(id: Int) = trusted?.acceptsDevice(id) != false

    fun bind(target: TrustedTypingProfile, owner: Any): Boolean {
        if (enrolled || evidence != null || windows != 0 || !target.seal(owner)) return false
        trusted = target
        enrolled = true
        return true
    }

    fun reserveVisit(): Boolean {
        if (offered || personal == null || previous != null || windows != 0) return false
        offered = true
        return true
    }

    fun snapshot(): TrustedVisit? {
        val risk = personal ?: return null
        if (!offered || previous != null || windows != 0 || fingerprints.size != ENROLL) return null
        return TrustedVisit(reference.copyOf(), risk.copy(), fingerprints.toIntArray())
    }

    private fun discardEnrollment() {
        enrollment.forEach { it.fill(0.0) }
        enrollment.clear()
    }

    private fun advance(features: DoubleArray): ContinuousTypingSignal? {
        val required = when {
            enrolled -> VERIFY
            evidence != null -> SHORT_ENROLL
            else -> ENROLL
        }
        if (!enrolled && evidence == null) enrollment.add(features.copyOf())
        for (i in batch.indices) batch[i] += features[i] / required
        windows++
        val signal = when {
            enrolled && evidence != null -> evidence.update(reference, batch, windows)
            windows < required -> null
            !enrolled -> {
                batch.copyInto(reference)
                if (evidence == null) {
                    personal = PersonalTypingRisk(enrollment, reference)
                    discardEnrollment()
                }
                enrolled = true
                ContinuousTypingSignal.BASELINE_READY
            }
            else -> {
                val multi = trusted
                val decision = if (multi == null) {
                    personalRisk = personal?.assess(reference, batch, previous)
                    if (matches(reference, batch)) ContinuousTypingSignal.CONSISTENT else ContinuousTypingSignal.RECHECK
                } else {
                    val result = multi.assess(batch, previous) ?: return ContinuousTypingSignal.UNAVAILABLE
                    personalRisk = result.second
                    result.first
                }
                previous = batch.copyInto(previous ?: DoubleArray(SIZE))
                decision
            }
        }
        if (windows == required) {
            batch.fill(0.0)
            evidence?.resetProbe()
            windows = 0
        }
        return signal
    }

    companion object {
        const val KEYS = 50
        const val ENROLL = 12
        const val SHORT_ENROLL = 6
        const val VERIFY = 6
        const val WINDOW_MS = 30_000L
        private const val SIZE = 18

        /** Release times are in press order. Overlap and release reordering are meaningful. */
        fun features(down: LongArray, up: LongArray): DoubleArray? {
            if (down.size != KEYS) return null
            return timingMoments(down, up)
        }

        /** The offline sentence benchmark can measure shorter sequences without padding.
         * Live capture always goes through features and its exact window size check. */
        internal fun timingMoments(down: LongArray, up: LongArray): DoubleArray? {
            val count = down.size
            if (count !in 5..KEYS || up.size != count || down[0] < 0) return null
            val holds = DoubleArray(count)
            val presses = DoubleArray(count - 1)
            val releases = DoubleArray(count - 1)
            val vector = DoubleArray(SIZE)
            var latest = down[0]
            for (i in down.indices) {
                if (down[i] < down[0] || up[i] <= down[i] || up[i] - down[0] >= WINDOW_MS) return null
                latest = maxOf(latest, up[i])
                val hold = (up[i] - down[i]).coerceIn(10, 400)
                holds[i] = ln(hold.toDouble())
                if (hold < 60) vector[13]++
                if (hold > 110) vector[14]++
                if (i == 0) continue
                val interval = down[i] - down[i - 1]
                if (interval < 0) return null
                presses[i - 1] = ln(interval.coerceIn(20, 1000).toDouble())
                releases[i - 1] = ln((up[i] - up[i - 1]).coerceIn(20, 1000).toDouble())
                val flight = down[i] - up[i - 1]
                if (flight < 0) vector[12]++
                if (interval >= 500) vector[15]++
                if (flight in 0..39) vector[16]++
                if (holds[i] == holds[i - 1]) vector[17]++
            }
            if (latest - down[0] < 25L * count ||
                holds.all { it == holds[0] } || presses.all { it == presses[0] }) return null
            describe(holds, vector, 0)
            describe(presses, vector, 4)
            describe(releases, vector, 8)
            for (i in 12 until SIZE) vector[i] /= if (i == 13 || i == 14) count.toDouble() else count - 1.0
            return vector
        }

        private fun describe(values: DoubleArray, output: DoubleArray, offset: Int) {
            val mean = values.average()
            var variance = 0.0
            var lag = 0.0
            var change = 0.0
            for (i in values.indices) {
                val delta = values[i] - mean
                variance += delta * delta
                if (i > 0) {
                    lag += delta * (values[i - 1] - mean)
                    change += abs(values[i] - values[i - 1])
                }
            }
            variance /= values.size
            output[offset] = mean
            output[offset + 1] = ln(maxOf(0.02, sqrt(variance)))
            output[offset + 2] = lag / (values.size - 1) / maxOf(0.0025, variance)
            output[offset + 3] = change / (values.size - 1)
        }

        fun matches(reference: DoubleArray, probe: DoubleArray): Boolean = distance(reference, probe) < 4.0

        internal fun distance(reference: DoubleArray, probe: DoubleArray): Double {
            if (reference.size != SIZE || probe.size != SIZE) return Double.POSITIVE_INFINITY
            return residual(reference, probe).sumOf { it * it }
        }

        internal fun residual(reference: DoubleArray, probe: DoubleArray): DoubleArray {
            require(reference.size == SIZE && probe.size == SIZE)
            val transformed = DoubleArray(SIZE)
            var weight = 0
            for (i in 0 until SIZE) {
                val delta = reference[i] - probe[i]
                for (j in 0..i) transformed[j] += delta * whitening[weight++]
            }
            return transformed
        }

        // Lower triangle of the regularized inverse covariance factor, fitted on differences
        // between sessions, never on the test writers. See benchmark/CONTINUOUS.md.
        private val whitening = doubleArrayOf(
            21.36801361, -0.1110966084, 10.2025749, -0.08559222724, -3.743031581, 10.52877937,
            -0.21712112, -23.00070531, 6.324320247, 28.4419219, -2.479338838, -0.8702286769,
            -0.08775363651, -0.8880107111, 20.07816116, 0.7354770863, -0.4342760639, -1.790794241,
            0.6187161754, 0.8815755655, 19.44155054, -0.1628711154, -0.2898629034, 0.9840454257,
            -0.7443536817, -0.3544933998, -1.2326629, 17.23161103, 0.5338938007, 1.99101091,
            2.230079967, 2.682775374, 2.950737886, -13.52751101, 8.925144654, 17.02126599,
            -0.8976095391, 1.684272828, 0.7624190411, 1.140322227, -9.798747176, 0.2021221992,
            0.07583058676, -1.062471289, 16.83047505, -1.592751417, -3.765711333, -1.157506449,
            -2.709555196, -1.630743777, -6.277106677, -4.527321596, -0.2829916457, 2.624925633,
            18.53209071, 0.4839139763, 1.46325741, -0.9922498939, 1.155250263, 0.9311046493,
            -5.291557262, -9.241192444, -0.9139977942, -0.1340569389, -2.921927163, 14.38717586,
            -0.857519549, 0.2339591108, 2.891912343, -3.468630392, -1.561075889, -0.5397358968,
            0.0790998547, -7.260550967, 0.5139507882, -14.39193161, 7.950095023, 13.9706231,
            -6.486294203, -1.850524523, -5.031031327, -0.1091673353, 7.231117822, -2.6132411,
            -0.8082406923, -2.453036134, 14.36165378, -5.0996895, -4.516657998, -3.686858728,
            20.8567935, 8.929094422, -1.772076625, -0.9105312576, -6.711724446, 0.2655593845,
            0.7781384829, 0.3358803467, 0.43089589, 1.136859203, -0.2490465408, 0.8503080134,
            -1.285915236, 3.724108932, 20.58387466, -10.31705502, -0.8408039311, -1.729555631,
            -1.411516665, -2.535818476, 1.017205988, 1.451950334, 0.3453852279, -3.431045051,
            0.9786729387, 0.8787304196, -0.7848611442, -5.177963147, 3.666374048, 10.97717267,
            2.791240138, 1.064358916, 0.8681714762, 1.171331802, -13.59600681, -7.639280706,
            -3.393489151, -4.023238147, -22.08206491, -8.531743608, -11.93143217, -8.143281551,
            7.504785154, -1.722469109, 1.150320295, 34.27064746, -2.317443569, 4.198223996,
            -1.100710783, 5.187393927, 8.479850941, -0.3634489235, -0.4567303768, -1.18576523,
            11.03368099, -0.1919731741, 1.050827361, -1.903138104, 0.9615429416, 5.447397849,
            -0.9659231601, 7.819798528, 23.99861934, 0.3661223338, -3.814376776, -3.867534117,
            10.93162084, -2.209049435, -5.294106274, -2.384136805, 7.306811526, 0.7621748676,
            -5.126036351, 1.154626986, 4.993018655, 5.900722183, -6.861133625, 7.868645246,
            1.34322013, 5.518986257, 54.2652934
        )
    }
}

/** Scaled Manhattan distance in the same coordinates as the standard monitor.
 * Only variation in the original twelve trusted windows sets the weights. */
internal class PersonalTypingRisk private constructor(private val weights: DoubleArray) {
    constructor(enrollment: List<DoubleArray>, reference: DoubleArray) : this(DoubleArray(reference.size)) {
        require(enrollment.size == ContinuousTypingProfile.ENROLL)
        for (window in enrollment) {
            val delta = ContinuousTypingProfile.residual(reference, window)
            for (i in delta.indices) weights[i] += abs(delta[i]) / enrollment.size
        }
        // Shrink toward equal weights. An unstable owner cannot raise the total allowance.
        val mean = weights.average()
        for (i in weights.indices) {
            val relative = if (mean > 0.0) (weights[i] / mean).coerceIn(0.5, 2.0) else 1.0
            weights[i] = 2.0 / (1.0 + relative)
        }
        val scale = weights.average()
        for (i in weights.indices) weights[i] /= scale
    }

    fun score(reference: DoubleArray, probe: DoubleArray): Double {
        val delta = ContinuousTypingProfile.residual(reference, probe)
        return delta.indices.sumOf { weights[it] * abs(delta[it]) }
    }

    fun assess(
        reference: DoubleArray, probe: DoubleArray, previous: DoubleArray? = null
    ): BehaviorRiskLevel {
        val distance = ContinuousTypingProfile.distance(reference, probe)
        if (!distance.isFinite()) return BehaviorRiskLevel.UNCERTAIN
        if (distance >= CAP) return BehaviorRiskLevel.ELEVATED
        if (score(reference, probe) < LIMIT) return BehaviorRiskLevel.LOW
        // One adjacent check can corroborate a borderline result, never mask a large change.
        if (previous != null) {
            val pair = DoubleArray(probe.size) { (previous[it] + probe[it]) / 2.0 }
            if (ContinuousTypingProfile.distance(reference, pair) < CAP && score(reference, pair) < LIMIT)
                return BehaviorRiskLevel.LOW
        }
        return BehaviorRiskLevel.UNCERTAIN
    }

    fun clear() = weights.fill(0.0)

    fun copy() = PersonalTypingRisk(weights.copyOf())

    companion object {
        // Frozen on KeyRecs development writers. Never substitute for the D < 4 rule.
        const val LIMIT = 6.25
        const val CAP = 8.0
    }
}

internal class TrustedVisit(val mean: DoubleArray, val risk: PersonalTypingRisk, val keys: IntArray) {
    fun clear() {
        mean.fill(0.0)
        risk.clear()
        keys.fill(0)
    }
}

/**
 * In-memory keyboard evidence across two or three independently authenticated visits.
 * Pass a dedicated opaque token, compared by identity. Keep neither account names nor
 * Android contexts here. Close on opt-out, account or hardware change. No disk export.
 */
class TrustedTypingProfile(ownerToken: Any) : AutoCloseable {
    private var owner: Any? = ownerToken
    private var device: Int? = null
    private var latest = 0L
    private var pending = false
    private var sealed = false
    private val visits = mutableListOf<TrustedVisit>()
    val visitCount get() = synchronized(this) { visits.size }
    internal val active get() = synchronized(this) { owner != null }

    /** The host consumes a fresh primary-auth grant outside the profile lock. */
    @JvmSynthetic
    internal fun enroll(
        token: Any, keyboard: Int, serial: Long, source: ContinuousTypingProfile, confirm: () -> Boolean
    ): Boolean {
        synchronized(this) {
            if (owner !== token || pending || sealed || visits.size >= 3 || serial <= latest ||
                device != null && keyboard != device || !source.reserveVisit()) return false
            latest = serial
            pending = true
        }
        try {
            if (!confirm()) return false
            synchronized(this) {
                if (owner !== token || sealed) return false
                val next = source.snapshot() ?: return false
                if (visits.any { prior -> next.keys.any { it in prior.keys } || prior.mean.contentEquals(next.mean) }) {
                    next.clear()
                    return false
                }
                device = keyboard
                visits.add(next)
                return true
            }
        } finally {
            synchronized(this) { pending = false }
        }
    }

    @Synchronized
    internal fun seal(token: Any): Boolean {
        if (owner !== token || pending || visits.size < 2) return false
        sealed = true
        return true
    }

    @Synchronized
    internal fun acceptsDevice(id: Int) = owner != null && id == device

    @Synchronized
    internal fun allows(hash: Int) = owner != null && visits.none { hash in it.keys }

    /** Only the original reference controls the standard signal. Later visits are advisory. */
    @Synchronized
    internal fun assess(probe: DoubleArray, previous: DoubleArray?): Pair<ContinuousTypingSignal, BehaviorRiskLevel>? {
        if (!sealed || owner == null) return null
        val first = visits.first()
        val signal = if (ContinuousTypingProfile.matches(first.mean, probe)) ContinuousTypingSignal.CONSISTENT
            else ContinuousTypingSignal.RECHECK
        val levels = visits.map { it.risk.assess(it.mean, probe, previous) }
        val support = visits.filter { ContinuousTypingProfile.distance(it.mean, probe) < PersonalTypingRisk.CAP }
        val corroborated = if (support.size < 2) false else {
            val center = DoubleArray(probe.size) { i -> support.sumOf { it.mean[i] / support.size } }
            ContinuousTypingProfile.matches(center, probe) || BehaviorRiskLevel.LOW in levels
        }
        val level = when {
            levels.first() == BehaviorRiskLevel.LOW || corroborated -> BehaviorRiskLevel.LOW
            levels.all { it == BehaviorRiskLevel.ELEVATED } -> BehaviorRiskLevel.ELEVATED
            else -> BehaviorRiskLevel.UNCERTAIN
        }
        return signal to level
    }

    @Synchronized
    override fun close() {
        owner = null
        device = null
        visits.forEach { it.clear() }
        visits.clear()
    }
}

/** Running mismatch over prefixes. Overlapping prefixes are not independent probabilities. */
private class SequentialEvidence {
    private val reference = IntArray(BINS)
    private val probe = IntArray(BINS)
    private var mismatch = 0.0

    fun record(down: LongArray, up: LongArray, enrolled: Boolean) {
        val counts = if (enrolled) probe else reference
        for (i in down.indices) {
            counts[bin(HOLD, up[i] - down[i])]++
            if (i == 0) continue
            counts[PRESS_START + bin(INTERVAL, down[i] - down[i - 1])]++
            counts[FLIGHT_START + bin(FLIGHT, down[i] - up[i - 1])]++
            counts[RELEASE_START + bin(INTERVAL, up[i] - up[i - 1])]++
        }
    }

    fun update(baseline: DoubleArray, batch: DoubleArray, count: Int): ContinuousTypingSignal? {
        // A previous prefix exhausted the budget. Consume the rest without opening another trial.
        if (mismatch >= LIMIT) return null
        val mean = DoubleArray(batch.size) { batch[it] * ContinuousTypingProfile.VERIFY / count }
        var cost = ContinuousTypingProfile.distance(baseline, mean) / 4.0
        mean.fill(0.0)
        for (i in probe.indices) {
            val delta = sqrt(reference[i].toDouble() / ContinuousTypingProfile.SHORT_ENROLL + 0.1) -
                sqrt(probe[i].toDouble() / count + 0.1)
            val weight = if (i < PRESS_START || i in FLIGHT_START until RELEASE_START) 2 else 1
            cost += weight * delta * delta
        }
        mismatch += count * count * cost
        return when {
            !mismatch.isFinite() -> ContinuousTypingSignal.UNAVAILABLE
            mismatch >= LIMIT -> ContinuousTypingSignal.RECHECK
            count < ContinuousTypingProfile.VERIFY -> null
            // Sequential agreement alone must never relax the original distance cutoff.
            ContinuousTypingProfile.matches(baseline, batch) -> ContinuousTypingSignal.CONSISTENT
            else -> ContinuousTypingSignal.RECHECK
        }
    }

    fun resetProbe() {
        probe.fill(0)
        mismatch = 0.0
    }

    fun clear() {
        reference.fill(0)
        resetProbe()
    }

    private companion object {
        // Upper inclusive edges in milliseconds. The extra bin includes the entire upper tail.
        val HOLD = longArrayOf(30, 45, 55, 65, 75, 85, 95, 105, 115, 130, 150, 175, 210, 260, 330)
        val INTERVAL = longArrayOf(30, 50, 70, 90, 110, 130, 150, 175, 200, 230, 265, 305, 355, 420, 510, 650, 850)
        val FLIGHT = longArrayOf(-80, -55, -35, -20, -10, 0, 10, 20, 35, 55, 80, 110, 145, 185, 235, 305, 410, 600)
        val PRESS_START = HOLD.size + 1
        val FLIGHT_START = PRESS_START + INTERVAL.size + 1
        val RELEASE_START = FLIGHT_START + FLIGHT.size + 1
        val BINS = RELEASE_START + INTERVAL.size + 1
        val LIMIT = 11.0 * (1..ContinuousTypingProfile.VERIFY).sumOf { it * it }

        fun bin(edges: LongArray, value: Long): Int {
            val index = edges.binarySearch(value)
            return if (index >= 0) index else index.inv()
        }
    }
}
