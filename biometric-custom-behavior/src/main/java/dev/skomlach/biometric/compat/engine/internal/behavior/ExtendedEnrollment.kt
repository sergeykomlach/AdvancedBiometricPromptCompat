package dev.skomlach.biometric.compat.engine.internal.behavior

import kotlin.math.ln

internal enum class EnrollmentPolicy { STANDARD, ADAPTIVE, EXTENDED }

/**
 * An in-memory second set of three attempts for slow, unsettled hardware typing.
 * Only a complete selection of three references can leave the capture session.
 */
internal class ExtendedEnrollment private constructor(
    private val original: List<BehaviorSample>,
    private val baseline: BehaviorMatcher.EnrollmentStep,
    private val practice: List<BehaviorSample>,
    private val pattern: Pattern
) {
    private enum class Pattern { WEAK_HOLDS, WEAK_GAPS, EARLY_ACCELERATION }

    val remaining get() = BehaviorMatcher.REQUIRED - practice.size

    private fun pendingOrFallback(): BehaviorMatcher.EnrollmentStep {
        // A consistent triple can still end with an inconsistent pair. No next
        // attempt could then pass the sliding three-sample consistency check.
        if (!BehaviorMatcher.consistent((original + practice).takeLast(2), hardware)) return baseline
        return BehaviorMatcher.EnrollmentStep(original.drop(1), original.first(), this)
    }

    fun append(next: BehaviorSample): BehaviorMatcher.EnrollmentStep? {
        val all = original + practice
        if (all.any { BehaviorMatcher.duplicates(it, next, hardware) } ||
            !BehaviorMatcher.consistent(all.takeLast(2) + next, hardware)
        ) return null

        // Complete the existing fourth-sample policy exactly once, even if practice later fails.
        val fallback = if (baseline.practiceSample == null) baseline else
            BehaviorMatcher.enrollmentStep(baseline.samples, next, hardware, true, baseline.practiceSample)
                ?: return null
        val recent = practice + next
        if (pattern == Pattern.EARLY_ACCELERATION) {
            val attempts = (all + next).map { BehaviorMatcher.timingFeatures(it, false) }
            if (!sustainedAcceleration(attempts) || overlaps(attempts.last())) return fallback
            if (remaining == 1) return selectAfterAcceleration(recent, attempts.takeLast(recent.size), fallback)
        }
        if (remaining > 1) return ExtendedEnrollment(original, fallback, recent, pattern).pendingOrFallback()

        val initial = BehaviorMatcher.calibration(original)
        val vectors = recent.map { BehaviorMatcher.timingFeatures(it, false) }
        val practiced = BehaviorMatcher.calibration(recent, vectors)
        val tempo = HardwarePractice.mean(initial.centers, gaps)
        val change = tempo - HardwarePractice.mean(practiced.centers, gaps)
        if (!practiced.variableRhythm || change <= HardwarePractice.SMALL_DRIFT || change > MAX_TEMPO_CHANGE) return fallback

        // Replace the whole set only if the previously weak hold pattern has settled
        // and the new inter-press pattern is independently repeatable.
        val useRecent = pattern == Pattern.WEAK_HOLDS && agrees(vectors, 0.80, 0.80)
        val selected = if (useRecent) recent else original.drop(1) + next
        if (!useRecent && !BehaviorMatcher.consistent(selected, hardware)) return fallback
        val candidate = if (useRecent) practiced else {
            val anchored = selected.map { BehaviorMatcher.timingFeatures(it, false) }
            if (!agrees(anchored, 0.40, 0.60)) return fallback
            val profile = BehaviorMatcher.calibration(selected, anchored)
            // Two original anchors must still capture at least half the observed
            // acceleration without overshooting the full practice set.
            val improvement = tempo - HardwarePractice.mean(profile.centers, gaps)
            if (improvement !in (change / 2)..change) return fallback
            profile
        }
        if (!candidate.variableRhythm || candidate.scale > BehaviorMatcher.calibration(fallback.samples).scale)
            return fallback
        return BehaviorMatcher.EnrollmentStep(selected, extendedSelection = true)
    }

    private fun selectAfterAcceleration(
        recent: List<BehaviorSample>, vectors: List<List<Double>>, fallback: BehaviorMatcher.EnrollmentStep
    ): BehaviorMatcher.EnrollmentStep {
        // Preserve the variable-rhythm scoring regime. If practice has become too
        // uniform, keep the first two attempts spanning the initial change of pace.
        if (!agrees(vectors, MIN_AGREEMENT, MIN_AGREEMENT)) return fallback
        val practiced = BehaviorMatcher.calibration(recent, vectors)
        val selected = if (practiced.variableRhythm) recent else original.take(2) + recent.last()
        val candidate = if (practiced.variableRhythm) practiced else {
            if (!BehaviorMatcher.consistent(selected, hardware)) return fallback
            val anchored = selected.map { BehaviorMatcher.timingFeatures(it, false) }
            if (!agrees(anchored, MIN_AGREEMENT, MIN_AGREEMENT)) return fallback
            BehaviorMatcher.calibration(selected, anchored)
        }
        val previous = BehaviorMatcher.calibration(fallback.samples)
        val change = HardwarePractice.mean(previous.centers, gaps) - HardwarePractice.mean(candidate.centers, gaps)
        if (!previous.variableRhythm || !candidate.variableRhythm || candidate.scale >= previous.scale ||
            change <= 0.0 || change > MAX_TEMPO_CHANGE
        ) return fallback
        return BehaviorMatcher.EnrollmentStep(selected, extendedSelection = true)
    }

    companion object {
        private const val MIN_AGREEMENT = 0.30
        private const val MAX_TEMPO_CHANGE = 0.45
        private val slowStart = ln(400.0)
        private val hardware = BehaviorSource.HARDWARE
        private val holds = 0 until 10
        private val gaps = 10 until 19

        fun start(
            samples: List<BehaviorSample>, baseline: BehaviorMatcher.EnrollmentStep
        ): BehaviorMatcher.EnrollmentStep {
            if (!BehaviorMatcher.hasVariableRhythm(samples)) return baseline
            val vectors = samples.map { BehaviorMatcher.timingFeatures(it, false) }
            if (vectors.any(::overlaps)) return baseline

            val hold = HardwarePractice.agreement(vectors, holds) ?: return baseline
            val gap = HardwarePractice.agreement(vectors, gaps) ?: return baseline
            val weakest = minOf(hold, gap)
            if (weakest < MIN_AGREEMENT) return baseline
            val pattern = when {
                vectors.all { HardwarePractice.mean(it, gaps) > slowStart } && weakest < 0.60 ->
                    if (hold < 0.60) Pattern.WEAK_HOLDS else Pattern.WEAK_GAPS
                weakest < 0.80 && sustainedAcceleration(vectors) -> Pattern.EARLY_ACCELERATION
                else -> return baseline
            }
            return ExtendedEnrollment(samples, baseline, emptyList(), pattern).pendingOrFallback()
        }

        private fun overlaps(row: List<Double>) = gaps.any { i -> row[i] <= row[i - gaps.first] }

        private fun sustainedAcceleration(vectors: List<List<Double>>): Boolean {
            val first = HardwarePractice.mean(vectors.first(), gaps)
            if (first <= slowStart || !HardwarePractice.stableHolds(vectors, holds)) return false
            return vectors.drop(1).all {
                val interval = HardwarePractice.mean(it, gaps)
                interval <= slowStart && first - interval > 0.20
            }
        }

        private fun agrees(vectors: List<List<Double>>, minHolds: Double, minGaps: Double) =
            (HardwarePractice.agreement(vectors, holds) ?: 0.0) >= minHolds &&
                (HardwarePractice.agreement(vectors, gaps) ?: 0.0) >= minGaps
    }
}
