package dev.skomlach.biometric.compat.engine.internal.behavior

/** Paired local study. The ordinary decision always uses only the first three anchors. */
fun main() {
    require(System.console() == null)
    var id = 0
    for (subjects in readHandwriting().values) for ((owner, data) in subjects) {
        id++
        val token = Any()
        val refs = data.references(BehaviorSource.FINGER)
        val profile = BehaviorChallenge.enrollFingerWriting(token, refs.map { it.strokePoints })
        if (profile == null) {
            println("skip $id")
            continue
        }
        profile.use {
            val added = data.laterEnrollment.isNotEmpty() && profile.addTrustedFingerSession(
                token, 1, data.laterEnrollment.map { it.strokePoints }
            ) { true }
            println("enrolled $id ${if (added) 1 else 0}")
            fun trial(kind: String, probe: BehaviorSample) {
                val base = profile.study(probe)
                if (base == null) {
                    // A stricter replay guard must not quietly exclude an ordinary success.
                    requireNotNull(BehaviorChallenge.enrollSignature(HandwritingTool.FINGER,
                        refs.map { it.strokePoints })).use { control ->
                        check(control.study(probe)?.legacy != true)
                    }
                    return report(id, kind, false, null, 0.0, 0.0)
                }
                val contact = base.contact
                val match = base.legacy || base.fingerRisk == BehaviorRiskLevel.LOW
                report(id, kind, base.legacy, if (match) BehaviorVerdict.RECOGNIZED else BehaviorVerdict.REJECTED,
                    when {
                        contact == null -> -1.0
                        contact.first < BehaviorChallenge.FingerAssessment.LIMIT &&
                            base.imitationRisk != null && base.imitationRisk != BehaviorRiskLevel.ELEVATED -> 1.0
                        else -> 0.0
                    },
                    contact?.supported?.coerceAtMost(1.0) ?: -1.0,
                    base.imitationRisk ?: BehaviorRiskLevel.UNCERTAIN,
                    contact?.supported?.let { it < BehaviorChallenge.FingerAssessment.LIMIT } == true)
            }
            for ((actor, other) in subjects) for (probe in other.probes)
                trial(if (actor == owner) "g" else "r", probe)
            for (probe in data.imitations) trial("i", probe)
        }
    }
    println("end")
}
