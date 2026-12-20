package dev.skomlach.biometric.compat.utils

import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class BiometricTouchGuardTest {
    @Test fun obscuredOrHiddenGestureCancelsOnceAndRequiresANewDown() {
        val guard = BiometricTouchGuard()
        val received = mutableListOf<Int>()
        fun send(action: Int, flags: Int = 0, visible: Boolean = true) {
            val event = MotionEvent.obtain(1L, 2L, action, 1,
                arrayOf(MotionEvent.PointerProperties().apply { id = 0 }),
                arrayOf(MotionEvent.PointerCoords()), 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
            try {
                guard.dispatch(event, visible) { received.add(it.actionMasked) }
            } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED)
        send(MotionEvent.ACTION_UP)
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_MOVE, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
        send(MotionEvent.ACTION_UP)
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_UP, visible = false)
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_UP)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), received)
    }
}
