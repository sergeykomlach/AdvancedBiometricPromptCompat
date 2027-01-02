package dev.skomlach.behavior.lab

import android.content.SharedPreferences
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorCaptureData
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorMatcher
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorMode
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorQualityIssue
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorSample
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorSource
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorTemplateStore
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import dev.skomlach.common.storage.editProtected
import dev.skomlach.common.storage.protectedKeys

internal enum class TrialType { ENROLL, GENUINE, IMPOSTOR, IMITATION }

internal class Trial(val writer: Int, val target: Int, val session: Int, val kind: TrialType, consent: Boolean) {
    companion object {
        private const val MAX_PARTICIPANTS = 99
        private const val MAX_SESSIONS = 8
        val participants = 1..MAX_PARTICIPANTS
        val sessions = 1..MAX_SESSIONS
    }

    init {
        require(consent && writer in participants && target in participants && session in sessions)
        require((writer == target) == (kind == TrialType.ENROLL || kind == TrialType.GENUINE))
        require((session == 1) == (kind == TrialType.ENROLL))
    }
}

// Only the isolated lab can consume a handle, immediately after its own explicit submit.
// No account, authentication or profile mutation. Each record stays inside protected preferences.
internal class StudyRecords(private val prefs: SharedPreferences = getProtectedPreferences("behavior_study_v1")) {
    private val codec = BehaviorTemplateStore { prefs }

    fun save(trial: Trial, capture: BehaviorCaptureData) {
        val sample = capture.samples.single()
        val source = capture.source
        require(capture.account == null && source != BehaviorSource.RAW && !source.external)
        require(sample.mode == BehaviorMode.SIGNATURE || sample.phrase == CHALLENGE)
        require(sample.hasValidStructure() && sample.hasRequiredDataForMode() &&
            sample.qualityIssue(source) == BehaviorQualityIssue.NONE &&
            BehaviorMatcher.consistent(listOf(sample), source))
        val keys = prefs.protectedKeys()
        check(keys.size < MAX_RECORDS)
        val ordinal = keys.map { it.substringBefore('_').toInt() }.maxOrNull()?.plus(1) ?: 1
        val key = "${ordinal}_${trial.target}_${trial.writer}_${trial.session}_${trial.kind}_${source.name}"
        val encoded = codec.serializeTemplates(listOf(sample))
        check(encoded.length <= MAX_RECORD_CHARS)
        prefs.editProtected { putString(key, encoded) }
    }

    /** Keep all session-one captures separate from later trials. */
    fun evaluate(target: Int, source: BehaviorSource): String {
        var refs = emptyList<BehaviorSample>()
        val trials = mutableListOf<Pair<TrialType, BehaviorSample>>()
        val keys = prefs.protectedKeys().sortedBy { it.substringBefore('_').toInt() }
        for (key in keys) {
            val fields = key.split('_', limit = FIELD_COUNT)
            if (fields[TARGET].toInt() != target || fields[SOURCE] != source.name) continue
            val kind = TrialType.valueOf(fields[KIND])
            val sample = codec.deserializeTemplates(checkNotNull(prefs.getString(key, null)), source).single()
            if (kind == TrialType.ENROLL) {
                refs = BehaviorMatcher.nextEnrollment(refs, sample, source) ?: refs
            } else trials += kind to sample
        }
        if (refs.size != BehaviorMatcher.REQUIRED) return "Enrollment ${refs.size} of ${BehaviorMatcher.REQUIRED}"
        return trials.groupBy({ it.first }, { it.second }).map { (kind, probes) ->
            val accepted = probes.count { BehaviorMatcher.matches(BehaviorMatcher.score(refs, it, source), it, source) }
            "$kind accepted $accepted/${probes.size}"
        }.joinToString("\n").ifEmpty { "Enrollment complete" }
    }

    fun withdraw(participant: Int) {
        require(participant in Trial.participants)
        val selected = prefs.protectedKeys().filter {
            val fields = it.split('_', limit = FIELD_COUNT)
            fields[TARGET].toInt() == participant || fields[WRITER].toInt() == participant
        }
        prefs.editProtected { selected.forEach { remove(it) } }
    }

    companion object {
        const val CHALLENGE = "biometrics"
        private const val MAX_RECORDS = 512
        private const val MAX_RECORD_CHARS = 131_072
        // v1 key = ordinal_target_writer_session_kind_source. Source names can contain '_'.
        private const val TARGET = 1
        private const val WRITER = 2
        private const val KIND = 4
        private const val SOURCE = 5
        private const val FIELD_COUNT = SOURCE + 1
    }
}
