package dev.skomlach.biometric.compat.utils

import android.os.Build
import android.view.MotionEvent
import androidx.annotation.RestrictTo

@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@JvmSynthetic
fun isTouchObscured(event: MotionEvent): Boolean =
    event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0 ||
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        event.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0

/** Never deliver the tail of a hidden or obscured gesture to a prompt control. */
internal class BiometricTouchGuard {
    private var tracking = false

    fun dispatch(event: MotionEvent, visible: Boolean, deliver: (MotionEvent) -> Boolean): Boolean {
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        if (!visible || isTouchObscured(event)) {
            if (tracking) {
                tracking = false
                val cancel = MotionEvent.obtain(event.downTime, event.eventTime, MotionEvent.ACTION_CANCEL,
                    event.x, event.y, 0)
                try { deliver(cancel) } finally { cancel.recycle() }
            }
            return true
        }
        if (!down && !tracking) return true
        tracking = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
        return deliver(event)
    }
}
