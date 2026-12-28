package dev.skomlach.biometric.compat.engine.internal.behavior

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.widget.EditText
import android.widget.LinearLayout
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [CaptureInputManager::class])
class BehaviorMonitorModeTest {
    private val signals = mutableListOf<ContinuousTypingSignal>()

    private fun focused(block: (EditText) -> Unit) {
        BiometricPromptCompat.apiEnabled(false)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.applicationContext.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        val view = EditText(activity)
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(view)
            addView(EditText(activity))
        })
        view.requestFocus()
        controller.windowFocusChanged(true)
        try {
            assertTrue(view.hasFocus() && view.hasWindowFocus() && view.isShown)
            block(view)
        } finally {
            controller.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }

    private fun session(view: EditText) = ContinuousTypingSession(view, signals::add).also {
        it.start(Runnable::run, Runnable::run)
        assertEquals(ContinuousTypingSignal.READY, signals.last())
    }

    private fun event(start: Long, action: Int, key: Int = KeyEvent.KEYCODE_A,
                      flags: Int = KeyEvent.FLAG_FROM_SYSTEM) =
        KeyEvent(start, SystemClock.uptimeMillis(), action, key, 0, 0, KEYBOARD, 30 + key,
            flags, InputDevice.SOURCE_KEYBOARD)

    private fun type(monitor: ContinuousTypingSession, index: Int, key: Int) {
        val start = SystemClock.uptimeMillis()
        monitor.observe(event(start, KeyEvent.ACTION_DOWN, key))
        ShadowSystemClock.advanceBy(Duration.ofMillis(70L + index * 13 % 23))
        monitor.observe(event(start, KeyEvent.ACTION_UP, key))
        ShadowSystemClock.advanceBy(Duration.ofMillis(90L + index * 7 % 31))
    }

    @Test fun noCharacterEchoOrListenerReplacementAndNoProfileReuse() = focused { field ->
        field.setText("host owned")
        val listener = field.keyListener
        val inputType = field.inputType
        val monitor = session(field)
        monitor.use {
            repeat(600) { type(monitor, it, KeyEvent.KEYCODE_A) }
            assertEquals(ContinuousTypingSignal.BASELINE_READY, signals.last())
            assertNull(monitor.personalRisk)
            repeat(300) { type(monitor, it + 600, KeyEvent.KEYCODE_B) }
            assertEquals(ContinuousTypingSignal.CONSISTENT, signals.last())
            assertEquals(BehaviorRiskLevel.LOW, monitor.personalRisk)
        }
        assertNull(monitor.personalRisk)
        assertEquals("host owned", field.text.toString())
        assertSame(listener, field.keyListener)
        assertEquals(inputType, field.inputType)
        type(monitor, 0, KeyEvent.KEYCODE_A)
        assertEquals(3, signals.size)
        session(field).use { fresh ->
            repeat(300) { type(fresh, it, KeyEvent.KEYCODE_B) }
            assertEquals(ContinuousTypingSignal.READY, signals.last())
        }
    }

    @Test fun sequentialMonitorEnrolsAtThreeHundredAndEndsOnFocusLoss() = focused { field ->
        field.setText("host owned")
        val monitor = ContinuousTypingSession(field, signals::add, sequential = true)
        monitor.start(Runnable::run, Runnable::run)
        repeat(299) { type(monitor, it, KeyEvent.KEYCODE_A) }
        assertEquals(listOf(ContinuousTypingSignal.READY), signals)
        type(monitor, 299, KeyEvent.KEYCODE_A)
        assertEquals(ContinuousTypingSignal.BASELINE_READY, signals.last())
        repeat(300) { type(monitor, it + 300, KeyEvent.KEYCODE_B) }
        assertEquals(ContinuousTypingSignal.CONSISTENT, signals.last())
        assertNull(monitor.personalRisk)
        assertEquals("host owned", field.text.toString())
        assertTrue((field.parent as LinearLayout).getChildAt(1).requestFocus())
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
        type(monitor, 601, KeyEvent.KEYCODE_B)
        assertEquals(4, signals.size)
    }

    @Test fun trustedVisitRechecksOwnershipAndSkipsEnrollmentOnlyOnANewBoundSession() = focused { field ->
        val owner = Any()
        val trusted = TrustedTypingProfile(owner)
        session(field).use { monitor ->
            assertFalse(monitor.saveTrustedVisit(trusted, owner, 1) { fail(); true })
            repeat(600) { type(monitor, it, KeyEvent.KEYCODE_A) }
            assertFalse(monitor.saveTrustedVisit(trusted, owner, 1) { monitor.close(); true })
            assertEquals(0, trusted.visitCount)
        }
        repeat(2) { visit ->
            session(field).use { monitor ->
                repeat(600) { type(monitor, it + visit * 600, KeyEvent.KEYCODE_A) }
                assertTrue(monitor.saveTrustedVisit(trusted, owner, visit + 2L) { true })
            }
        }
        val other = session(field)
        assertFalse(other.useTrustedProfile(trusted, Any()))
        val replacement = KEYBOARD + 1
        field.context.applicationContext.connectInput(replacement, InputDevice.SOURCE_KEYBOARD,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        session(field).use { monitor ->
            assertTrue(monitor.useTrustedProfile(trusted, owner))
            val now = SystemClock.uptimeMillis()
            monitor.observe(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_B, 0, 0,
                replacement, 32, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD))
            assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
            assertNull(monitor.personalRisk)
        }
        session(field).use { monitor ->
            assertTrue(monitor.useTrustedProfile(trusted, owner))
            repeat(300) { type(monitor, it + 1200, KeyEvent.KEYCODE_B) }
            assertEquals(ContinuousTypingSignal.CONSISTENT, signals.last())
            assertNotNull(monitor.personalRisk)
            trusted.close()
            assertNull(monitor.personalRisk)
            type(monitor, 1600, KeyEvent.KEYCODE_C)
            assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
        }
    }

    @Test fun rejectSecretOrAmbiguousInputAndDoNotTakeOverExistingCapture() = focused { field ->
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertThrows(IllegalArgumentException::class.java) {
            BehaviorMonitorMode.CONTINUOUS_TYPING.start(field, signals::add)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BehaviorMonitorMode.CONTINUOUS_TYPING.startSequential(field, signals::add)
        }
        field.inputType = InputType.TYPE_CLASS_TEXT
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(field)
        try {
            session(field).use { monitor ->
                assertThrows(IllegalStateException::class.java) {
                    BehaviorCaptureBinding(builder, BehaviorMode.TYPING, onReady = {}).start()
                }
                monitor.observe(event(SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN,
                    flags = KeyEvent.FLAG_SOFT_KEYBOARD))
                assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
            }
            BehaviorCaptureBinding(builder, BehaviorMode.TYPING, onReady = {}).use { it.start() }
        } finally {
            builder.release()
        }
    }

    @Test fun pendingCheckCannotResumeAfterCloseAndTimeoutReleasesOwnership() = focused { field ->
        var pending: Runnable? = null
        val first = ContinuousTypingSession(field, signals::add)
        first.start({ pending = it }, Runnable::run)
        first.close()
        val replacement = session(field)
        pending!!.run()
        assertEquals(listOf(ContinuousTypingSignal.READY), signals)
        replacement.observe(event(SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
        session(field).close()
    }

    @Test fun aPendingCaptureCannotCrossAChangeToPasswordInput() = focused { field ->
        val monitor = session(field)
        val start = SystemClock.uptimeMillis()
        monitor.observe(event(start, KeyEvent.ACTION_DOWN))
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        monitor.observe(event(start, KeyEvent.ACTION_UP))
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
        field.inputType = InputType.TYPE_CLASS_TEXT
        type(monitor, 1, KeyEvent.KEYCODE_B)
        assertEquals(2, signals.size)
    }

    @Test fun overlapAcrossWindowBoundaryAndFocusLoss() = focused { field ->
        val monitor = session(field)
        repeat(49) { type(monitor, it, KeyEvent.KEYCODE_A) }
        val start = SystemClock.uptimeMillis()
        monitor.observe(event(start, KeyEvent.ACTION_DOWN))
        ShadowSystemClock.advanceBy(Duration.ofMillis(45))
        type(monitor, 50, KeyEvent.KEYCODE_B)
        monitor.observe(event(start, KeyEvent.ACTION_UP))
        repeat(49) { type(monitor, it + 51, KeyEvent.KEYCODE_B) }
        assertEquals(listOf(ContinuousTypingSignal.READY), signals)
        assertTrue((field.parent as LinearLayout).getChildAt(1).requestFocus())
        assertFalse(field.hasFocus())
        assertEquals(ContinuousTypingSignal.UNAVAILABLE, signals.last())
        monitor.close()
    }
}
