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
class StudyProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val run = runCatching {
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
                for (i in 0..3) {
                    val sample = synthetic(mode, i)
                    val trial = if (i == 3) Trial(1, 1, 2, TrialType.GENUINE, true)
                        else Trial(1, 1, 1, TrialType.ENROLL, true)
                    study.save(trial, BehaviorCaptureData(null, source, listOf(sample)))
                }
                check("1/1" in study.evaluate(1, source))
            }
            result.putString("step", "withdraw")
            check(prefs.protectedKeys().size == 24)
            val other = BehaviorCaptureData(null, BehaviorSource.FINGER, listOf(synthetic(BehaviorMode.SIGNATURE, 4)))
            study.save(Trial(2, 1, 2, TrialType.IMITATION, true), other)
            study.save(Trial(2, 2, 1, TrialType.ENROLL, true), other)
            study.withdraw(1)
            check(prefs.protectedKeys().size == 1 && study.evaluate(2, BehaviorSource.FINGER) == "Enrollment 1 of 3")
            study.withdraw(2)
            check(prefs.protectedKeys().isEmpty())
            val probe = synthetic(BehaviorMode.COMBINED, 3)
            check(history.checkAndRemember(probe, 100, false) == BehaviorReplayDecision.ACCEPT)
            check(history.checkAndRemember(probe, 101, false) == BehaviorReplayDecision.REJECT_REPLAY)
            result.putString("trials", "26 synthetic, replay rejected, withdrawal verified")
            for ((name, channel) in listOf("meu" to BehaviorChannel.TOUCH_KEYS,
                    "cmu" to BehaviorChannel.HARDWARE_KEYS, "signeeg" to BehaviorChannel.STYLUS)) {
                result.putString("step", name)
                val metadata = targetContext.assets.open("$name.json").bufferedReader().use { JSONObject(it.readText()) }
                check(metadata.getString("dataset") == name && metadata.getInt("schema") == 1)
                check(runCatching {
                    BehaviorLiteRt.install(targetContext, channel, "$name.tflite", "00".repeat(32), 0.5f)
                }.exceptionOrNull() is IllegalArgumentException)
                val score = BehaviorLiteRt.install(targetContext, channel, "$name.tflite",
                    metadata.getString("sha256"), metadata.getDouble("threshold").toFloat())
                val difference = abs(score - metadata.getDouble("zeros"))
                check(difference < 1e-4)
                result.putDouble("${name}Error", difference)
            }
            val registry = BehaviorModels.registry
            val source = BehaviorSource.HARDWARE_STYLUS
            val refs = (0..2).map { synthetic(BehaviorMode.COMBINED, it) }
            val policy = checkNotNull(registry.policy(source, refs.first()))
            check(policy.split(',').size == 2)
            val times = List(8) {
                measureNanoTime { registry.verify(policy, source, refs, probe) } / 1_000_000.0
            }.sorted()
            result.putDouble("medianMs", (times[3] + times[4]) / 2)
            result.putDouble("maxMs", times.last())
            result.putString("step", "done")
        }
        run.exceptionOrNull()?.let { result.putString("error", it.javaClass.simpleName + " at " + it.stackTrace.firstOrNull()?.lineNumber) }
        finish(if (run.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun synthetic(mode: BehaviorMode, offset: Int): BehaviorSample {
        val down = if (mode == BehaviorMode.SIGNATURE) emptyList() else List(10) { it * 130L + it * it }
        val points = if (mode == BehaviorMode.TYPING) emptyList() else List(61) {
            BehaviorPoint(4f * it, 30f * sin(it * 0.3f) + offset, 1600L + 10L * it)
        }
        return BehaviorSample(mode, StudyRecords.CHALLENGE.takeIf { down.isNotEmpty() }, down,
            down.mapIndexed { i, time -> time + 50 + i * 3 + offset }, points)
    }
}
