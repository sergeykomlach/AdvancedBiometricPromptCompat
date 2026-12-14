package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider.RealCameraProvider
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** Instructions only. The activity itself cannot start capture, even when relaunched. */
class FacePresentationActivity : Activity() {
    @Volatile var focused = false
        private set
    @Volatile var interrupted = false
        private set

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) {
            finishAndRemoveTask()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val instructions = TextView(this).apply {
            val padding = (resources.displayMetrics.density * 32).toInt()
            setPadding(padding, padding, padding, padding)
            textSize = 20f
            text = "FaceTF camera test\n\nHold the subject still until this window closes. " +
                "No photos are saved. Press Back to stop."
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(instructions)
        })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (focused && !hasFocus) interrupted = true
        focused = hasFocus
    }

    override fun onPause() {
        interrupted = true
        super.onPause()
    }

    fun requireForeground() {
        check(focused && !interrupted && !isFinishing &&
            getSystemService(PowerManager::class.java)?.isInteractive == true &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        ) { "Camera test interrupted" }
    }
}

/** Manual, paired PAD measurement. No template, identity comparison or authentication result. */
class MiniFasNetPresentationTest {
    @Test
    fun compareCrops() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("class")?.substringBefore('#') == javaClass.name)
        assumeTrue(args.containsKey("faceTfPresentation"))
        val presentation = requireNotNull(args.getString("faceTfPresentation"))
        require(presentation in setOf("live", "print", "video"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "dev.skomlach.biometric.custom.face.tf.test")
        check(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        val intent = Intent(context, FacePresentationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as FacePresentationActivity
        try {
            val timeout = SystemClock.elapsedRealtime() + 4000
            while (!activity.focused && !activity.interrupted && SystemClock.elapsedRealtime() < timeout) {
                SystemClock.sleep(25)
            }
            activity.requireForeground()
            val config = TfLiteBackendHelper.resolveRuntimeConfig(TensorFlowFaceConfig())
            val pad = FaceAntiSpoofing.createManaged(
                context.assets, TfBackendSelection(TfBackend.CPU, 2, "paired PAD test"),
                config.antiSpoofingCpuThreads, config.antiSpoofingScoreThreshold
            )
            try {
                check(pad.waitUntilReady())
                val series = Series(config, pad)
                capture(activity, series)
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("stream", "\n$presentation $series\n")
                })
                series.verify(presentation == "live")
            } finally {
                pad.close()
            }
        } finally {
            instrumentation.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }

    private fun capture(activity: FacePresentationActivity, series: Series) {
        val provider = RealCameraProvider(activity.applicationContext)
        val camera = checkNotNull(provider.selectCaptureCamera()).also { check(it.trusted) }
        val error = AtomicReference<Throwable?>()
        val detector = FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .build())
        try {
            activity.requireForeground()
            val deadline = SystemClock.elapsedRealtime() + 7500
            provider.setCaptureDiscontinuityListener { series.reset() }
            provider.startWithDeferredBitmap(detector, { faces, create ->
                if (error.get() == null && SystemClock.elapsedRealtime() < deadline) {
                    try {
                        activity.requireForeground()
                        val face = faces.singleOrNull()
                        if (face == null) series.reset()
                        else useOwnedFrame(create(), { it.bitmap.recycle() }) { series.observe(it, face) }
                    } catch (failure: Throwable) {
                        error.compareAndSet(null, failure)
                    }
                }
            }, { code, _ -> error.compareAndSet(null, IllegalStateException("Camera error $code")) },
                source = camera, stabilize = true)
            while (error.get() == null && SystemClock.elapsedRealtime() < deadline) {
                activity.requireForeground()
                SystemClock.sleep(50)
            }
        } finally {
            provider.stop()
            detector.close()
        }
        error.get()?.let { throw it }
        activity.requireForeground()
    }

    // Provider callbacks are serialized. Read the summaries only after stop() has detached them.
    private class Series(private val config: EffectiveTensorFlowFaceConfig, private val pad: FaceAntiSpoofing) {
        private val quality = FaceQualityEvaluator()
        private val baseline = Votes(config)
        private val candidate = Votes(config)
        private var streak = 0
        private var frames = 0
        private var changed = 0
        private var blurred = 0

        fun reset() {
            streak = 0
            baseline.resetPending()
            candidate.resetPending()
        }

        fun observe(frame: FaceFrame, face: Face) {
            quality.rejection(frame, face, config)?.let {
                if (it == FaceQualityRejection.BLUR) blurred++
                return reset()
            }
            val image = frame.bitmap
            val aligned = alignIntelFace(image, face) ?: return reset()
            if (aligned !== image) aligned.recycle()
            val box = face.boundingBox
            val standard = miniFasNetCropBounds(box, image.width, image.height) ?: return reset()
            val narrow = miniFasNetCropBounds(box, image.width, image.height, 1.4) ?: return reset()
            fun score(bounds: Rect): Float {
                val input = checkNotNull(createMiniFasNetInput(image, bounds))
                val result = try { checkNotNull(pad.evaluate(input)) } finally { input.recycle() }
                check(result.backend == TfBackend.CPU && result.value in 0f..1f)
                return result.value
            }
            val different = standard != narrow
            val candidateFirst = different && frames % 2 == 1
            val initial = score(if (candidateFirst) narrow else standard)
            val standardScore = if (candidateFirst) score(standard) else initial
            val narrowScore = if (candidateFirst || !different) initial else score(narrow)
            if (different) changed++
            frames++
            // Without a stored identity, consecutive eligible frames simulate identity warmup.
            streak++
            val ready = streak >= config.antiSpoofingWarmupMatches
            baseline.record(standardScore, ready, different)
            candidate.record(narrowScore, ready, different)
        }

        fun verify(live: Boolean) {
            val decisions = listOf(baseline.first, candidate.first)
            if (!live) check(FaceAntiSpoofingDecision.PASS !in decisions) { "Presentation passed PAD: $this" }
            check(frames > 0) { "Inconclusive, no paired frames" }
            check(changed > 0) { "Inconclusive, identical crop bounds" }
            check(FaceAntiSpoofingDecision.PENDING !in decisions) { "Inconclusive, missing decision: $this" }
            check(baseline.compared && candidate.compared) { "Inconclusive, identical deciding crops: $this" }
            val expected = if (live) FaceAntiSpoofingDecision.PASS else FaceAntiSpoofingDecision.SPOOF
            check(decisions.all { it == expected }) { "Expected $expected for both crops: $this" }
        }

        override fun toString() = "paired=$frames changed=$changed blur=$blurred baseline=[$baseline] candidate=[$candidate]"
    }

    private class Votes(private val config: EffectiveTensorFlowFaceConfig) {
        private val window = FaceAntiSpoofingWindow(
            config.antiSpoofingWindowSize, config.antiSpoofingMinFramesToDecide, config.antiSpoofingScoreThreshold
        )
        var first = FaceAntiSpoofingDecision.PENDING
            private set
        private var rejected = 0
        private var differentVotesRemaining = 0
        val compared get() = differentVotesRemaining > 0

        fun resetPending() {
            if (first != FaceAntiSpoofingDecision.PENDING) return
            window.reset()
            differentVotesRemaining = 0
        }

        fun record(score: Float, ready: Boolean, different: Boolean) {
            if (score >= config.antiSpoofingScoreThreshold) rejected++
            if (!ready || first != FaceAntiSpoofingDecision.PENDING) return
            // A changed crop during warmup or after the decision cannot validate that decision.
            differentVotesRemaining = if (different) config.antiSpoofingWindowSize
                else (differentVotesRemaining - 1).coerceAtLeast(0)
            first = window.add(score)
        }

        override fun toString() = "first=$first compared=$compared rejected=$rejected"
    }
}
