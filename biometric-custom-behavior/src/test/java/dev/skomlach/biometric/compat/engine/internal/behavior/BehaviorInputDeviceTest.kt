package dev.skomlach.biometric.compat.engine.internal.behavior

import android.app.Activity
import android.content.Context
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricPromptCompat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowInputManager
import org.robolectric.shadows.ShadowMotionEvent
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@Implements(InputManager::class)
class CaptureInputManager : ShadowInputManager() {
    @Implementation fun isInputDeviceEnabled(deviceId: Int): Boolean = deviceId != DISABLED
    var rejectEvents = false

    @Implementation(minSdk = 30)
    public override fun verifyInputEvent(event: InputEvent): Any? =
        if (rejectEvents) null else super.verifyInputEvent(event)

    companion object { const val DISABLED = 101 }
}

internal const val SCREEN = 15
internal const val KEYBOARD = 16

internal fun Context.captureDevices(): ShadowInputManager =
    Shadow.extract(getSystemService(InputManager::class.java))

internal fun Context.connectInput(id: Int, sources: Int, keyboardType: Int = InputDevice.KEYBOARD_TYPE_NONE) {
    val device = Shadow.newInstanceOf(InputDevice::class.java)
    ReflectionHelpers.setField(device, "mId", id)
    ReflectionHelpers.setField(device, "mSources", sources)
    ReflectionHelpers.setField(device, "mKeyboardType", keyboardType)
    captureDevices().addInputDevice(device)
}

internal fun EditText.typePhysicalKey(index: Int, delta: Long = 0, flags: Int = KeyEvent.FLAG_FROM_SYSTEM) {
    val start = SystemClock.uptimeMillis()
    fun key(action: Int) = KeyEvent(start, SystemClock.uptimeMillis(), action,
        KeyEvent.KEYCODE_A + index, 0, 0, KEYBOARD, 30 + index, flags, InputDevice.SOURCE_KEYBOARD)
    dispatchKeyEvent(key(KeyEvent.ACTION_DOWN))
    ShadowSystemClock.advanceBy(Duration.ofMillis(60 + index * 5 + delta))
    dispatchKeyEvent(key(KeyEvent.ACTION_UP))
    ShadowSystemClock.advanceBy(Duration.ofMillis(80L + index * 12L))
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, shadows = [CaptureInputManager::class])
class BehaviorInputDeviceTest {
    @Test fun stylusRequiresAdvertisedAxesAndKeepsTheHistoryOfEachPoint() {
        val context = RuntimeEnvironment.getApplication()
        val source = InputDevice.SOURCE_STYLUS
        context.connectInput(SCREEN, source)
        val device = requireNotNull(InputDevice.getDevice(SCREEN))
        // connectInput creates a constructor-free shadow of the Android device.
        ReflectionHelpers.setField(device, "mMotionRanges", arrayListOf<InputDevice.MotionRange>())
        fun addRange(axis: Int) {
            fun number(value: Float) = ReflectionHelpers.ClassParameter.from(Float::class.javaPrimitiveType, value)
            ReflectionHelpers.callInstanceMethod<Unit>(device, "addMotionRange",
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, axis),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, source),
                number(-1f), number(1f), number(0f), number(0f), number(0f))
        }
        fun coords(value: Float) = MotionEvent.PointerCoords().apply {
            pressure = value
            orientation = -value
            setAxisValue(MotionEvent.AXIS_TILT, value / 2)
        }
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val move = MotionEvent.obtain(100L, 110L, MotionEvent.ACTION_MOVE, 1, arrayOf(pointer),
            arrayOf(coords(0.4f)), 0, 0, 1f, 1f, SCREEN, 0, source, 0)
        try {
            move.addBatch(120L, arrayOf(coords(0.8f)), 0)
            Shadow.extract<ShadowMotionEvent>(move).setDevice(device)
            addRange(MotionEvent.AXIS_PRESSURE)
            addRange(MotionEvent.AXIS_TILT)
            assertNull(StylusPoint.fromEvent(move, 1))
            addRange(MotionEvent.AXIS_ORIENTATION)
            val trace = requireNotNull(StylusPoint.fromEvent(move, 1))
            assertEquals(listOf(110L, 120L), trace.map { it.point.timestampMs })
            assertEquals(listOf(0.4f, 0.8f), trace.map { it.point.pressure })
            assertEquals(listOf(0.2f, 0.4f), trace.map { it.tiltRadians })
            assertEquals(listOf(-0.4f, -0.8f), trace.map { it.azimuthRadians })
            assertTrue(trace.all { it.point.strokeId == 1 })
            move.action = MotionEvent.ACTION_DOWN
            assertNull(StylusPoint.fromEvent(move, 1))
            move.action = MotionEvent.ACTION_CANCEL
            assertNull(StylusPoint.fromEvent(move, 1))
        } finally {
            move.recycle()
        }
    }

    @Config(sdk = [24, 29])
    @Test fun availabilityTracksRealInputIncludingDisconnect() {
        val context = RuntimeEnvironment.getApplication()
        val manager = BehaviorBiometricManager(context)
        context.connectInput(3, InputDevice.SOURCE_MOUSE)
        context.connectInput(4, InputDevice.SOURCE_TOUCHPAD)
        context.connectInput(5, InputDevice.SOURCE_KEYBOARD)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            context.connectInput(CaptureInputManager.DISABLED, InputDevice.SOURCE_TOUCHSCREEN)
        }
        assertFalse(manager.isHardwareDetected())
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        assertTrue(manager.isHardwareDetected())
        context.captureDevices().removeInputDevice(SCREEN)
        assertFalse(manager.isHardwareDetected())
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        assertTrue(manager.isHardwareDetected())
        context.captureDevices().removeInputDevice(KEYBOARD)
        assertFalse(manager.isHardwareDetected())
    }

    @Test fun numericKeypadsQualifyButNavigationButtonsAloneDoNot() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC)
        val manager = BehaviorBiometricManager(context)
        context.captureDevices().addInputDeviceKeys(KEYBOARD, intArrayOf(KeyEvent.KEYCODE_DPAD_LEFT))
        assertFalse(manager.isHardwareDetected())
        context.captureDevices().addInputDeviceKeys(KEYBOARD,
            intArrayOf(KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_1))
        assertTrue(manager.isHardwareDetected())
    }

    @Test fun bindingNeedsHardwareForTypingAndBothChannelsForCombined() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        val touch = BehaviorInputDevices.read(context)
        assertTrue(touch.supports(BehaviorMode.SIGNATURE, touchKeys = false))
        assertTrue(touch.supports(BehaviorMode.COMBINED, touchKeys = true))
        assertFalse(touch.supports(BehaviorMode.TYPING, touchKeys = false))
        assertFalse(touch.supports(BehaviorMode.COMBINED, touchKeys = false))
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        assertTrue(BehaviorInputDevices.read(context).supports(BehaviorMode.COMBINED, touchKeys = false))
    }

    @Config(sdk = [30])
    @Test fun verifiedDownAndUpBindMovesWithoutRequiringVerificationOfMoveEvents() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        val manager = context.captureDevices() as CaptureInputManager
        val session = BehaviorInputSession(context, 100L)
        fun motion(action: Int, time: Long): Boolean {
            val props = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val e = MotionEvent.obtain(100L, time, action, 1, arrayOf(props),
                arrayOf(MotionEvent.PointerCoords()), 0, 0, 1f, 1f, SCREEN, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            return try { session.acceptTouch(e, null) } finally { e.recycle() }
        }
        manager.rejectEvents = true
        assertFalse(motion(MotionEvent.ACTION_DOWN, 100L))
        val key = KeyEvent(100L, 100L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 0,
            KEYBOARD, 30, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
        assertNull(session.keySlot(key, 0))
        manager.rejectEvents = false
        assertTrue(motion(MotionEvent.ACTION_DOWN, 100L))
        assertFalse(session.complete)
        manager.rejectEvents = true
        assertTrue(motion(MotionEvent.ACTION_MOVE, 101L))
        assertFalse(motion(MotionEvent.ACTION_UP, 102L))
        assertFalse(session.complete)
        manager.rejectEvents = false
        assertTrue(motion(MotionEvent.ACTION_UP, 102L))
        assertTrue(session.complete)
    }

    @Test fun touchOnlyHostCanOptIntoMeasuredKeysAndReleasesOnlyItsOwnView() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val input = EditText(activity.get())
        activity.get().setContentView(input)
        val host = FrameLayout(activity.get())
        val original = input.keyListener
        input.context.connectInput(SCREEN, InputDevice.SOURCE_TOUCHSCREEN)
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
        var calls = 0
        try {
            BehaviorCaptureBinding(builder, BehaviorMode.TYPING, onReady = { calls++ }).use { binding ->
                binding.start(host)
                assertFalse(input.showSoftInputOnFocus)
                val row = (host.getChildAt(0) as LinearLayout).getChildAt(0) as LinearLayout
                repeat(5) { index ->
                    val button = row.getChildAt(index)
                    val start = SystemClock.uptimeMillis()
                    fun touch(action: Int) {
                        val properties = MotionEvent.PointerProperties().apply {
                            id = 0
                            toolType = MotionEvent.TOOL_TYPE_FINGER
                        }
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1,
                            arrayOf(properties), arrayOf(MotionEvent.PointerCoords()), 0, 0, 1f, 1f,
                            SCREEN, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                        try { button.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                    touch(MotionEvent.ACTION_DOWN)
                    ShadowSystemClock.advanceBy(Duration.ofMillis(70L + index * 7L))
                    touch(MotionEvent.ACTION_UP)
                    ShadowSystemClock.advanceBy(Duration.ofMillis(95L + index * 15L))
                }
                assertEquals("qwert", input.text.toString())
                assertTrue(binding.submit())
                assertEquals(1, calls)
                host.addView(FrameLayout(activity.get()))
            }
            assertSame(original, input.keyListener)
            assertTrue(input.showSoftInputOnFocus)
            assertEquals(1, host.childCount)
        } finally {
            builder.release()
            activity.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }

    @Test fun physicalReleasesCannotArriveWithRegressingEventTimes() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        val session = BehaviorInputSession(context, 100L)
        fun send(i: Int, action: Int, down: Long, time: Long) = session.keySlot(
            KeyEvent(down, time, action, KeyEvent.KEYCODE_A + i, 0, 0, KEYBOARD, 30 + i,
                KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD), i)
        assertEquals(0, send(0, KeyEvent.ACTION_DOWN, 100, 100))
        assertEquals(1, send(1, KeyEvent.ACTION_DOWN, 140, 140))
        assertEquals(1, send(1, KeyEvent.ACTION_UP, 140, 190))
        assertNull(send(0, KeyEvent.ACTION_UP, 100, 180))
        assertFalse(session.complete)
    }

    @Config(sdk = [29, 30])
    @Test fun aReleaseMayReportTheLatestOverlappingPressTime() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        for (firstRelease in 0..1) {
            val session = BehaviorInputSession(context, 100L)
            fun send(i: Int, action: Int, down: Long, time: Long) = session.keySlot(
                KeyEvent(down, time, action, KeyEvent.KEYCODE_A + i, 0, 0, KEYBOARD, 30 + i,
                    KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD), i)
            assertEquals(0, send(0, KeyEvent.ACTION_DOWN, 100, 100))
            assertEquals(1, send(1, KeyEvent.ACTION_DOWN, 140, 140))
            assertEquals(firstRelease, send(firstRelease, KeyEvent.ACTION_UP, 140, 190))
            assertEquals(1 - firstRelease, send(1 - firstRelease, KeyEvent.ACTION_UP, 140, 240))
            assertTrue(session.complete)
        }
    }

    @Test fun releaseCannotUseAnUnobservedPressTimeOrAnotherScanCode() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        for ((down, scan) in listOf(130L to 30, 140L to 31)) {
            val session = BehaviorInputSession(context, 100L)
            fun send(i: Int, action: Int, start: Long, time: Long, code: Int) = session.keySlot(
                KeyEvent(start, time, action, KeyEvent.KEYCODE_A + i, 0, 0, KEYBOARD, code,
                    KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD), i)
            assertEquals(0, send(0, KeyEvent.ACTION_DOWN, 100, 100, 30))
            assertEquals(1, send(1, KeyEvent.ACTION_DOWN, 140, 140, 31))
            assertNull(send(0, KeyEvent.ACTION_UP, down, 190, scan))
            assertFalse(session.complete)
        }
    }

    @Test fun overlappingKeysRequireTwoDistinctCompletePairsEvenForCombinedInput() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        for (source in listOf(BehaviorSource.HARDWARE, BehaviorSource.HARDWARE_FINGER, BehaviorSource.HARDWARE_STYLUS)) {
            val session = BehaviorInputSession(context, 100L, listOf(source))
            fun send(i: Int, action: Int, time: Long, repeat: Int = 0) = session.keySlot(
                KeyEvent(100L + i * 40L, time, action, KeyEvent.KEYCODE_A + i, repeat, 0, KEYBOARD,
                    30 + i, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD), i)
            assertEquals(0, send(0, KeyEvent.ACTION_DOWN, 100))
            assertNull(send(0, KeyEvent.ACTION_DOWN, 110, repeat = 1))
            assertNull(send(0, KeyEvent.ACTION_DOWN, 120))
            assertEquals(1, send(1, KeyEvent.ACTION_DOWN, 140))
            assertEquals(0, send(0, KeyEvent.ACTION_UP, 190))
            assertFalse(session.complete)
            assertEquals(1, send(1, KeyEvent.ACTION_UP, 240))
            assertTrue(session.complete)
            assertNull(send(1, KeyEvent.ACTION_UP, 250))
        }
    }

    @Config(sdk = [29, 30])
    @Test fun deletingHeldKeyStillRequiresItsVerifiedRelease() {
        val context = RuntimeEnvironment.getApplication()
        context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        val session = BehaviorInputSession(context, 100L)
        fun send(code: Int, scan: Int, action: Int, down: Long, time: Long, next: Int) = session.keySlot(
            KeyEvent(down, time, action, code, 0, 0, KEYBOARD, scan,
                KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD), next)
        assertEquals(0, send(KeyEvent.KEYCODE_A, 30, KeyEvent.ACTION_DOWN, 100, 100, 0))
        assertNotNull(send(KeyEvent.KEYCODE_DEL, 14, KeyEvent.ACTION_DOWN, 120, 120, 1))
        assertNotNull(send(KeyEvent.KEYCODE_DEL, 14, KeyEvent.ACTION_UP, 120, 150, 0))
        assertFalse(session.complete)
        assertNull(send(KeyEvent.KEYCODE_A, 31, KeyEvent.ACTION_UP, 120, 170, 0))
        assertFalse(session.complete)
        assertEquals(BehaviorInputSession.DELETED_SLOT, send(KeyEvent.KEYCODE_A, 30, KeyEvent.ACTION_UP, 120, 180, 0))
        assertTrue(session.complete)
        assertNull(send(KeyEvent.KEYCODE_A, 30, KeyEvent.ACTION_UP, 100, 190, 0))
    }

    @Test fun nestedPhysicalPressesKeepReleaseTimesInKeyDownSlots() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val input = EditText(activity.get())
        activity.get().setContentView(input)
        input.context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
        var captured: BehaviorSample? = null
        try {
            BehaviorCaptureBinding(builder, BehaviorMode.TYPING, onReady = {
                captured = BehaviorCaptureSessionRegistry.consumeSample(
                    it.getLong(EXTRA_BEHAVIOR_SESSION_NONCE), SystemClock.elapsedRealtime(), false)
            }).use { binding ->
                binding.start()
                val start = SystemClock.uptimeMillis()
                fun event(index: Int, action: Int, down: Long, time: Long) {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(start + time - SystemClock.uptimeMillis()))
                    input.dispatchKeyEvent(KeyEvent(start + down, start + time, action, KeyEvent.KEYCODE_A + index,
                        0, 0, KEYBOARD, 30 + index, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD))
                }
                event(0, KeyEvent.ACTION_DOWN, 100, 100)
                event(1, KeyEvent.ACTION_DOWN, 140, 140)
                event(1, KeyEvent.ACTION_UP, 140, 190)
                event(0, KeyEvent.ACTION_UP, 100, 240)
                for (i in 2..4) input.typePhysicalKey(i)
                assertTrue(binding.submit())
                val sample = requireNotNull(captured)
                assertEquals("abcde", sample.phrase)
                assertEquals(listOf(140L, 50L), sample.keyUpTimesMs.zip(sample.keyDownTimesMs) { up, down ->
                    up - down
                }.take(2))
            }
        } finally {
            builder.release()
            activity.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }

    @Test fun timedTextChangesCannotBecomeKeyboardEvidence() {
        BiometricPromptCompat.apiEnabled(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val input = EditText(activity.get())
        activity.get().setContentView(input)
        input.context.connectInput(KEYBOARD, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        val builder = BiometricPromptCompat.Builder(BiometricAuthRequest.default()).setBehaviorTypingView(input)
        var calls = 0
        try {
            BehaviorCaptureBinding(builder, BehaviorMode.TYPING, onReady = { calls++ }).use { binding ->
                binding.start()
                "abcde".forEachIndexed { index, c ->
                    ShadowSystemClock.advanceBy(Duration.ofMillis(110L + index * 17L))
                    input.append(c.toString())
                }
                assertFalse(binding.submit())
                assertEquals(0, calls)
                assertFalse(builder.getExtras()?.containsKey(EXTRA_BEHAVIOR_SESSION_NONCE) == true)
                binding.restart()
                input.text.clear()
                repeat(5) { input.typePhysicalKey(it, flags = KeyEvent.FLAG_SOFT_KEYBOARD) }
                assertFalse(binding.submit())
                binding.restart()
                input.text.clear()
                repeat(5) { input.typePhysicalKey(it) }
                input.setText("other")
                assertFalse(binding.submit())
                assertEquals(0, calls)
                binding.restart()
                input.text.clear()
                repeat(5) { input.typePhysicalKey(it) }
                assertTrue(binding.submit())
                assertEquals(1, calls)
            }
        } finally {
            builder.release()
            activity.pause().stop().destroy()
            BiometricPromptCompat.apiEnabled(true)
        }
    }
}
