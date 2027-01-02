package dev.skomlach.behavior.lab

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorCaptureBinding
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorCaptureSessionRegistry
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorMode
import dev.skomlach.biometric.compat.engine.internal.behavior.EXTRA_BEHAVIOR_SESSION_NONCE
import java.util.concurrent.Executors

/** Operator-launched local study. Ignore all incoming intent data. */
internal class StudyActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var binding: BehaviorCaptureBinding? = null
    private var busy = false
    private var generation = 0
    private var active = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(PAGE_PADDING_PX, PAGE_PADDING_PX, PAGE_PADDING_PX, PAGE_PADDING_PX)
        }
        setContentView(ScrollView(this).apply {
            addView(page)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets, view)
                    .getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })
    }

    override fun onResume() {
        super.onResume()
        active = true
        if (!busy) setup()
    }

    override fun onPause() {
        active = false
        closeCapture()
        page.removeAllViews()
        super.onPause()
    }

    private fun closeCapture() {
        generation++
        binding?.close()
        binding = null
    }

    private fun text(label: String) = TextView(this).apply {
        text = label
        textSize = LABEL_SIZE_SP
        page.addView(this)
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        filterTouchesWhenObscured = true
        setOnClickListener { action() }
        page.addView(this)
    }

    private fun select(label: String, values: List<Any>) = Spinner(this).apply {
        id = View.generateViewId()
        this@StudyActivity.text(label).labelFor = id
        minimumHeight = (TOUCH_TARGET_DP * resources.displayMetrics.density).toInt()
        adapter = ArrayAdapter(this@StudyActivity, android.R.layout.simple_spinner_dropdown_item, values)
        page.addView(this)
    }

    private fun setup(message: String = "") {
        closeCapture()
        page.removeAllViews()
        text("Behavior study · local research only")
        val status = text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        status.text = message
        text("Use assigned numbers and a practice flourish. Never enter a password or a legal signature. " +
            "Use session 1 for enrollment and later sessions for tests. You can stop at any time.")
        val writer = select("Participant", Trial.participants.toList())
        val target = select("Reference participant", Trial.participants.toList())
        val session = select("Session", Trial.sessions.toList())
        val kind = select("Trial", TrialType.entries)
        val mode = select("Capture method", BehaviorMode.entries)
        val consent = CheckBox(this).apply {
            isSaveEnabled = false
            filterTouchesWhenObscured = true
            text = "I agree to save this practice sample, timings, stroke coordinates, pressure and input " +
                "source with the selected study numbers on this device until withdrawal or study end."
            page.addView(this)
        }
        button("Start one trial") {
            val trial = try {
                Trial(writer.selectedItem as Int, target.selectedItem as Int, session.selectedItem as Int,
                    kind.selectedItem as TrialType, consent.isChecked)
            } catch (_: IllegalArgumentException) {
                status.text = "Consent is required. Match the two numbers for enrollment or genuine trials. " +
                    "Use distinct numbers for impostor and imitation trials. Only enrollment uses session 1."
                return@button
            }
            capture(trial, mode.selectedItem as BehaviorMode)
        }
        button("Withdraw participant and erase related records") {
            val number = writer.selectedItem as Int
            AlertDialog.Builder(this@StudyActivity)
                .setMessage("Erase all records written by or targeting participant $number?")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Erase") { _, _ ->
                    if (active && !busy) work { withdraw(number); "Participant records erased" }
                }.show()
        }
    }

    private fun capture(trial: Trial, mode: BehaviorMode) {
        page.removeAllViews()
        val owner = ++generation
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), this)
        val keys = if (mode == BehaviorMode.SIGNATURE) null else {
            text("Type the practice word “${StudyRecords.CHALLENGE}” using the keys below or a physical keyboard.")
            val field = EditText(this).apply {
                isSaveEnabled = false
                hint = "Practice word"
                page.addView(this)
            }
            builder.setBehaviorTypingView(field)
            LinearLayout(this).apply { page.addView(this) }
        }
        if (mode != BehaviorMode.TYPING) {
            text("Draw the practice flourish below.")
            builder.setBehaviorSignatureContainer(FrameLayout(this).apply {
                contentDescription = "Practice drawing area"
                page.addView(this, -1, (DRAWING_HEIGHT_DP * resources.displayMetrics.density).toInt())
            })
        }
        val status = text("Checking input…").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val submit = button("Save this trial") { binding?.submit() }.apply { isEnabled = false }
        button("Cancel and discard") { setup("Trial discarded") }
        val handle = BehaviorCaptureBinding(builder, mode, onReady = { extras ->
            if (generation != owner || !active) return@BehaviorCaptureBinding
            val data = BehaviorCaptureSessionRegistry.consumeCapture(
                extras.getLong(EXTRA_BEHAVIOR_SESSION_NONCE), SystemClock.elapsedRealtime(), false)
            if (data == null) setup("Expired capture. No sample saved.")
            else work {
                save(trial, data)
                val result = runCatching { evaluate(trial.target, data.source) }.getOrDefault("Summary unavailable")
                "Saved · ${data.source}\n$result"
            }
        }, onError = { if (generation == owner) status.text = it })
        binding = handle
        handle.startAsync(keys) {
            if (generation == owner) {
                submit.isEnabled = true
                status.text = "Ready. Submit within 30 seconds."
            }
        }
    }

    private fun work(action: StudyRecords.() -> String) {
        closeCapture()
        busy = true
        page.removeAllViews()
        text("Updating encrypted records…")
        worker.execute {
            val result = try {
                StudyRecords().action()
            } catch (_: Exception) {
                "Could not confirm the update. Check the practice word and local protected storage."
            }
            runOnUiThread {
                busy = false
                if (active && !isFinishing && !isDestroyed) setup(result)
            }
        }
    }

    companion object {
        private const val PAGE_PADDING_PX = 32
        private const val LABEL_SIZE_SP = 18f
        private const val TOUCH_TARGET_DP = 48
        private const val DRAWING_HEIGHT_DP = 200
        private val worker = Executors.newSingleThreadExecutor()
    }
}
