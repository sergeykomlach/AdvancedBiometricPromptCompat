package dev.skomlach.biometric.compat.engine.internal.behavior

import java.util.Locale
import kotlin.math.abs

/** The Python driver checks the corpus digest and supplies consecutive anonymous owner numbers. */
internal object KeyboardStudy {
    private val hardware = BehaviorSource.HARDWARE
    private val holds = 0 until 10
    private val gaps = 10 until 19

    private class Profile(val samples: List<BehaviorSample>) {
        val timings = samples.map { BehaviorMatcher.timingFeatures(it, false) }
        private val centers = BehaviorMatcher.calibration(samples, timings).centers
        val dwell = RelativeRhythm(timings, centers, holds)
        val rhythm = RelativeRhythm(timings, centers, gaps)

        // Penalize large absolute changes as well as shape changes. No probes participate.
        fun variation() = timings.sumOf { sample ->
            dwell.error(sample) + rhythm.error(sample) +
                abs(HardwarePractice.mean(sample, holds) - dwell.level) +
                abs(HardwarePractice.mean(sample, gaps) - rhythm.level)
        }
    }

    private class Errors {
        var count = 0
        private var holdShift = 0.0
        private var gapShift = 0.0
        private var holdShape = 0.0
        private var gapShape = 0.0

        fun add(profile: Profile, times: List<Double>) {
            count++
            holdShift += abs(HardwarePractice.mean(times, holds) - profile.dwell.level)
            gapShift += abs(HardwarePractice.mean(times, gaps) - profile.rhythm.level)
            holdShape += profile.dwell.error(times)
            gapShape += profile.rhythm.error(times)
        }

        fun report(): String = if (count == 0) "none" else
            listOf(holdShift, gapShift, holdShape, gapShape).joinToString(",") {
                "%.4f".format(Locale.ROOT, it / count)
            }
    }

    private fun profile(samples: List<BehaviorSample>): Profile? =
        if (samples.all { it.usable(hardware) } && BehaviorMatcher.consistent(samples, hardware))
            Profile(samples) else null

    // In each of three sessions reserve the first two attempts. Select one per
    // session in chronological order, resolving ties by the earliest attempt.
    private fun stable(sessions: List<List<BehaviorSample>>): Profile? = sequence {
        for (a in sessions[0].take(2)) for (b in sessions[1].take(2)) for (c in sessions[2].take(2)) {
            profile(listOf(a, b, c))?.let { yield(it) }
        }
    }.minByOrNull { it.variation() }

    private fun extended(samples: List<BehaviorSample>): Profile? {
        var step = BehaviorMatcher.EnrollmentStep(emptyList())
        for (sample in samples.take(6)) {
            if (!sample.usable(hardware)) continue
            step = step.advance(sample, hardware, EnrollmentPolicy.EXTENDED) ?: continue
            if (step.samples.size == BehaviorMatcher.REQUIRED) return Profile(step.samples)
        }
        return null
    }

    private class Probe(val sample: BehaviorSample) {
        val times = BehaviorMatcher.timingFeatures(sample, false)
    }

    fun run(cmu: Boolean, transfer: Boolean = false) {
        // Raw trial labels and profile counts stay in the local evaluation pipe.
        require(System.console() == null)
        val owners = if (cmu) 51 else 99
        val sessionCount = if (cmu) 8 else 2
        val groups = List(owners) { List(sessionCount) { mutableListOf<BehaviorSample>() } }
        System.`in`.bufferedReader().forEachLine { row ->
            val fields = row.split(' ')
            val session = groups[fields[0].toInt()][fields[1].toInt() - 1]
            require(session.size < 110)
            session.add(parse(hardware, fields.drop(2)))
        }
        val sessions = groups.flatten()
        if (cmu) require(sessions.all { it.size == 50 }) else {
            require(sessions.all { it.size >= 6 })
            require(groups.sumOf { it[0].size } == 9878 && groups.sumOf { it[1].size } == 9894)
        }
        // Cross-corpus comparisons use exactly the same extended registration on both corpora.
        val multiSession = cmu && !transfer
        val strategies = if (multiSession) listOf("first", "across", "later", "stable") else listOf("extended")
        val enrolled = groups.map { attempts ->
            if (!multiSession) listOf(extended(attempts.first())) else listOf(
                profile(attempts[0].take(3)),
                profile(attempts.take(3).map { it.first() }),
                profile(attempts[0].take(2) + attempts[2].first()),
                stable(attempts.take(3))
            )
        }
        // Keep the exact screening mask inside the pipe. Equal counts can hide swapped trials.
        val screening = StringBuilder()
        val probes = groups.map { attempts ->
            attempts.drop(if (multiSession) 3 else 1).flatten().mapNotNull { sample ->
                val usable = sample.usable(hardware)
                screening.append(if (usable) '1' else '0')
                if (usable) Probe(sample) else null
            }
        }
        require(probes.all { it.isNotEmpty() })
        val rejects = strategies.map { Errors() }
        val accepts = strategies.map { Errors() }
        for (i in groups.indices) {
            val profiles = enrolled[i]
            // Pair all strategies on the same successfully enrolled owners.
            if (profiles.any { it == null }) {
                println("skip $i " + profiles.joinToString("") { if (it == null) "0" else "1" })
                continue
            }
            for ((s, value) in profiles.withIndex()) {
                val profile = requireNotNull(value)
                val decisions = if (transfer) StringBuilder() else null
                var genuine = 0
                var random = 0
                for (j in groups.indices) for (probe in probes[j]) {
                    val sample = probe.sample
                    val score = BehaviorMatcher.score(profile.samples, sample, hardware)
                    val matched = BehaviorMatcher.matches(score, sample, hardware)
                    decisions?.append(if (matched) '1' else '0')
                    if (i == j) {
                        if (matched) genuine++ else rejects[s].add(profile, probe.times)
                    } else if (matched) {
                        random++
                        accepts[s].add(profile, probe.times)
                    }
                }
                if (decisions != null) {
                    // Local offsets only. Recover the exact retained captures without reimplementing enrollment.
                    val indices = profile.samples.joinToString(",") { ref ->
                        groups[i][0].indexOfFirst { it === ref }.also { check(it in 0..5) }.toString()
                    }
                    println("paired $i $indices $decisions")
                }
                println("trial $i ${strategies[s]} ${probes[i].size} $genuine $random")
            }
        }
        for (s in strategies.indices) {
            println("errors ${strategies[s]} ${rejects[s].report()} ${accepts[s].report()}")
        }
        println("screening $screening")
    }
}
