package dev.skomlach.behavior.lab

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import dev.skomlach.biometric.behavior.litert.BehaviorLiteRt
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorCaptureData
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorChannel
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorMode
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorModels
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorPoint
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorReplayDecision
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorReplayHistory
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorSample
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorSource
import dev.skomlach.common.storage.SharedPreferenceProvider.getProtectedPreferences
import dev.skomlach.common.storage.protectedKeys
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sin
import kotlin.system.measureNanoTime

/** Synthetic-only probe in the local APK. No production accounts, study storage or external arguments. */
internal class StudyProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val run = runCatching {
            checkStudyRecords(result)
            checkModels(result)
            result.putString("step", "done")
        }
        run.exceptionOrNull()?.let {
            result.putString("error", it.javaClass.simpleName + " at " + it.stackTrace.firstOrNull()?.lineNumber)
        }
        finish(if (run.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun checkStudyRecords(result: Bundle) {
        result.putString("step", "consent")
        check(runCatching { Trial(1, 1, 1, TrialType.ENROLL, false) }.isFailure)
        check(runCatching { Trial(1, 1, 2, TrialType.IMITATION, true) }.isFailure)
        val prefs = getProtectedPreferences("behavior_synthetic_probe")
        check(prefs.protectedKeys().isEmpty())
        val study = StudyRecords(prefs)
        val history = BehaviorReplayHistory()
        for (source in listOf(BehaviorSource.KEYS, BehaviorSource.HARDWARE, BehaviorSource.STYLUS,
                BehaviorSource.FINGER, BehaviorSource.KEYS_FINGER, BehaviorSource.HARDWARE_STYLUS)) {
            result.putString("step", source.name)
            val mode = when (source) {
                BehaviorSource.KEYS, BehaviorSource.HARDWARE -> BehaviorMode.TYPING
                BehaviorSource.FINGER, BehaviorSource.STYLUS -> BehaviorMode.SIGNATURE
                else -> BehaviorMode.COMBINED
            }
            for (i in 0..REFERENCES) {
                val sample = synthetic(mode, i)
                val trial = if (i == REFERENCES) Trial(1, 1, 2, TrialType.GENUINE, true)
                    else Trial(1, 1, 1, TrialType.ENROLL, true)
                study.save(trial, BehaviorCaptureData(null, source, listOf(sample)))
            }
            check("1/1" in study.evaluate(1, source))
        }
        result.putString("step", "withdraw")
        check(prefs.protectedKeys().size == SYNTHETIC_TRIALS)
        val other = BehaviorCaptureData(null, BehaviorSource.FINGER,
            listOf(synthetic(BehaviorMode.SIGNATURE, REFERENCES + 1)))
        study.save(Trial(2, 1, 2, TrialType.IMITATION, true), other)
        study.save(Trial(2, 2, 1, TrialType.ENROLL, true), other)
        study.withdraw(1)
        check(prefs.protectedKeys().size == 1 && study.evaluate(2, BehaviorSource.FINGER) == "Enrollment 1 of 3")
        study.withdraw(2)
        check(prefs.protectedKeys().isEmpty())
        val probe = synthetic(BehaviorMode.COMBINED, REFERENCES)
        check(history.checkAndRemember(probe, FIRST_TIMESTAMP_MS, false) == BehaviorReplayDecision.ACCEPT)
        check(history.checkAndRemember(probe, FIRST_TIMESTAMP_MS + 1, false) == BehaviorReplayDecision.REJECT_REPLAY)
        result.putString("trials", "26 synthetic, replay rejected, withdrawal verified")
    }

    private fun checkModels(result: Bundle) {
        for ((name, channel) in listOf("meu" to BehaviorChannel.TOUCH_KEYS,
                "cmu" to BehaviorChannel.HARDWARE_KEYS, "signeeg" to BehaviorChannel.STYLUS)) {
            result.putString("step", name)
            val metadata = targetContext.assets.open("$name.json").bufferedReader().use {
                JSONObject(it.readText())
            }
            check(metadata.getString("dataset") == name && metadata.getInt("schema") == 1)
            check(runCatching {
                BehaviorLiteRt.install(targetContext, channel, "$name.tflite",
                    "00".repeat(SHA256_BYTES), INVALID_MODEL_THRESHOLD)
            }.exceptionOrNull() is IllegalArgumentException)
            val score = BehaviorLiteRt.install(targetContext, channel, "$name.tflite",
                metadata.getString("sha256"), metadata.getDouble("threshold").toFloat())
            val difference = abs(score - metadata.getDouble("zeros"))
            check(difference < MAX_SCORE_ERROR)
            result.putDouble("${name}Error", difference)
        }
        val registry = BehaviorModels.registry
        val source = BehaviorSource.HARDWARE_STYLUS
        val probe = synthetic(BehaviorMode.COMBINED, REFERENCES)
        val refs = (0 until REFERENCES).map { synthetic(BehaviorMode.COMBINED, it) }
        val policy = checkNotNull(registry.policy(source, refs.first()))
        check(policy.split(',').size == 2)
        val times = List(TIMED_RUNS) {
            measureNanoTime { registry.verify(policy, source, refs, probe) } / NANOS_PER_MS
        }.sorted()
        val middle = times.size / 2
        result.putDouble("medianMs", (times[middle - 1] + times[middle]) / 2)
        result.putDouble("maxMs", times.last())
    }

    private companion object {
        const val REFERENCES = 3
        const val SYNTHETIC_TRIALS = 24
        const val FIRST_TIMESTAMP_MS = 100L
        const val SHA256_BYTES = 32
        const val INVALID_MODEL_THRESHOLD = 0.5f
        const val MAX_SCORE_ERROR = 1e-4
        const val TIMED_RUNS = 8
        const val NANOS_PER_MS = 1_000_000.0
        const val KEY_INTERVAL_MS = 130L
        const val KEY_HOLD_MS = 50L
        const val HOLD_STEP_MS = 3
        const val POINT_COUNT = 61
        const val POINT_SPACING = 4f
        const val AMPLITUDE = 30f
        const val ANGLE_STEP = 0.3f
        const val STROKE_START_MS = 1600L
        const val POINT_INTERVAL_MS = 10L
    }

    private fun synthetic(mode: BehaviorMode, offset: Int): BehaviorSample {
        val down = if (mode == BehaviorMode.SIGNATURE) emptyList() else List(StudyRecords.CHALLENGE.length) {
            it * KEY_INTERVAL_MS + it * it
        }
        val points = if (mode == BehaviorMode.TYPING) emptyList() else List(POINT_COUNT) {
            BehaviorPoint(POINT_SPACING * it, AMPLITUDE * sin(it * ANGLE_STEP) + offset,
                STROKE_START_MS + POINT_INTERVAL_MS * it)
        }
        return BehaviorSample(mode, StudyRecords.CHALLENGE.takeIf { down.isNotEmpty() }, down,
            down.mapIndexed { i, time -> time + KEY_HOLD_MS + i * HOLD_STEP_MS + offset }, points)
    }
}
