package dev.skomlach.biometric.compat.engine.internal.behavior

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent

private val BehaviorSource.usesTouchKeys: Boolean
    get() = this == BehaviorSource.KEYS || this == BehaviorSource.KEYS_FINGER || this == BehaviorSource.KEYS_STYLUS

/** Short-lived inventory. Re-read it when starting or accepting a capture, including after hotplug. */
internal class BehaviorInputDevices private constructor(
    private val screens: Set<Int>,
    private val pens: Set<Int>,
    private val keyboards: Set<Int>
) {
    val directTouch get() = screens.isNotEmpty() || pens.isNotEmpty()
    val keyboard get() = keyboards.isNotEmpty()
    val available get() = BehaviorMode.entries.any { supports(it, touchKeys = true) }

    fun supports(mode: BehaviorMode, touchKeys: Boolean, sources: Collection<BehaviorSource> = BehaviorSource.entries) =
        sources.any { it.accepts(mode) && (touchKeys || !it.usesTouchKeys) && supports(it) }

    fun supports(source: BehaviorSource): Boolean = when (source) {
        BehaviorSource.KEYS -> directTouch
        BehaviorSource.FINGER, BehaviorSource.KEYS_FINGER -> screens.isNotEmpty()
        BehaviorSource.STYLUS, BehaviorSource.KEYS_STYLUS -> directTouch
        BehaviorSource.HARDWARE -> keyboard
        BehaviorSource.HARDWARE_FINGER -> keyboard && screens.isNotEmpty()
        BehaviorSource.HARDWARE_STYLUS -> keyboard && directTouch
        BehaviorSource.RAW, BehaviorSource.TEXT, BehaviorSource.TEXT_FINGER, BehaviorSource.TEXT_STYLUS -> false
    }

    fun hasKeyboard(id: Int) = id in keyboards
    fun hasDirectTouch(id: Int) = id in screens || id in pens

    fun accepts(event: MotionEvent): Boolean {
        if (event.pointerCount != 1 || event.isFromSource(InputDevice.SOURCE_MOUSE) ||
            event.isFromSource(InputDevice.SOURCE_TOUCHPAD)
        ) return false
        val screen = event.deviceId in screens && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
        return when (event.getToolType(0)) {
            MotionEvent.TOOL_TYPE_FINGER -> screen
            MotionEvent.TOOL_TYPE_STYLUS -> screen ||
                (event.deviceId in pens && event.isFromSource(InputDevice.SOURCE_STYLUS))
            else -> false
        }
    }

    companion object {
        private fun InputDevice.canType(): Boolean {
            if (keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true
            if (keyboardType != InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC) return false
            // A remote's navigation buttons alone do not provide text input.
            val keys = hasKeys(KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_1,
                KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_1)
            return keys.size == 4 && (keys[0] && keys[1] || keys[2] && keys[3])
        }

        fun read(context: Context): BehaviorInputDevices {
            val screens = mutableSetOf<Int>()
            val pens = mutableSetOf<Int>()
            val keyboards = mutableSetOf<Int>()
            try {
                val manager = context.getSystemService(InputManager::class.java)
                for (id in manager.inputDeviceIds) {
                    if (id <= 0) continue
                    val device = manager.getInputDevice(id) ?: continue
                    if (device.isVirtual || (Build.VERSION.SDK_INT >= 27 && !device.isEnabled)) continue
                    if (device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)) screens.add(id)
                    if (device.supportsSource(InputDevice.SOURCE_STYLUS)) pens.add(id)
                    if (device.supportsSource(InputDevice.SOURCE_KEYBOARD) && device.canType()) keyboards.add(id)
                }
            } catch (_: RuntimeException) {
                return BehaviorInputDevices(emptySet(), emptySet(), emptySet())
            }
            return BehaviorInputDevices(screens, pens, keyboards)
        }
    }
}

/** Per-session state. AOSP verifies touch DOWN and UP, so bind intervening moves to that pair. */
internal class BehaviorInputSession(
    private val context: Context,
    private val startedAt: Long,
    private val sources: Collection<BehaviorSource> = BehaviorSource.entries
) {
    private val devices = BehaviorInputDevices.read(context)
    private var touch: Touch? = null
    private var typingDevice: Int? = null
    private var signatureDevice: Int? = null
    private var lastKeyEventTime = startedAt
    private var latestPressTime = startedAt
    private val held = mutableMapOf<Int, Press>()
    private class Press(val down: Long, val scanCode: Int, var index: Int)
    private class Touch(val key: String?, val device: Int, val source: Int, val tool: Int,
                        val pointer: Int, val down: Long, var last: Long)

    var hardwareTyping = false
        private set
    val hasInput get() = typingDevice != null || signatureDevice != null
    val complete get() = touch == null && held.isEmpty()

    fun supports(mode: BehaviorMode, touchKeys: Boolean) = devices.supports(mode, touchKeys, sources)

    fun offersTouchKeys(mode: BehaviorMode) =
        sources.any { it.usesTouchKeys && it.accepts(mode) && devices.supports(it) }

    fun stillConnected(mode: BehaviorMode, source: BehaviorSource): Boolean {
        val current = BehaviorInputDevices.read(context)
        if (source !in sources || !source.accepts(mode) || !current.supports(source)) return false
        if (mode != BehaviorMode.TYPING && !current.hasDirectTouch(signatureDevice ?: return false)) return false
        if (mode == BehaviorMode.SIGNATURE) return true
        val id = typingDevice ?: return false
        return if (hardwareTyping) current.hasKeyboard(id) else current.hasDirectTouch(id)
    }

    private fun verified(event: InputEvent): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        return try {
            context.getSystemService(InputManager::class.java).verifyInputEvent(event) != null
        } catch (_: RuntimeException) {
            false
        }
    }

    fun acceptTouch(event: MotionEvent, key: String?): Boolean {
        if (!devices.accepts(event) || event.downTime < startedAt || event.eventTime < event.downTime ||
            (Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0)
        ) return false
        val id = event.deviceId
        val tool = event.getToolType(0)
        val pointer = event.getPointerId(0)
        val active = touch
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (active != null || event.historySize > 0 || !verified(event)) return false
            if (key == null) {
                if (signatureDevice != null && signatureDevice != id) return false
                signatureDevice = id
            } else {
                if (hardwareTyping || typingDevice != null && typingDevice != id) return false
                typingDevice = id
            }
            touch = Touch(key, id, event.source, tool, pointer, event.downTime, event.eventTime)
            return true
        }
        if (active == null || active.device != id || active.source != event.source ||
            active.key != key || active.tool != tool || active.pointer != pointer ||
            active.down != event.downTime || event.eventTime < active.last ||
            (event.historySize > 0 && event.getHistoricalEventTime(0) < active.last)
        ) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> active.last = event.eventTime
            MotionEvent.ACTION_UP -> {
                if (!verified(event)) return false
                touch = null
            }
            else -> return false
        }
        return true
    }

    /** Return the matching key-down slot, even when two physical keys overlap. */
    fun keySlot(event: KeyEvent, next: Int): Int? {
        val forbidden = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_EDITOR_ACTION or
            KeyEvent.FLAG_FALLBACK or KeyEvent.FLAG_VIRTUAL_HARD_KEY or KeyEvent.FLAG_CANCELED
        if (!devices.hasKeyboard(event.deviceId) || !event.isFromSource(InputDevice.SOURCE_KEYBOARD) ||
            typingDevice != null && (!hardwareTyping || typingDevice != event.deviceId) ||
            event.flags and forbidden != 0 || event.flags and KeyEvent.FLAG_FROM_SYSTEM == 0 ||
            event.repeatCount != 0 || event.scanCode <= 0 ||
            event.downTime < startedAt || event.eventTime < event.downTime ||
            event.eventTime < lastKeyEventTime || !verified(event)
        ) return null
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.keyCode in held) return null
                hardwareTyping = true
                typingDevice = event.deviceId
                latestPressTime = event.downTime
                if (event.keyCode == KeyEvent.KEYCODE_DEL && next > 0) {
                    // Keep verifying the removed key's release, but its slot can be reused immediately.
                    held.values.firstOrNull { it.index == next - 1 }?.index = DELETED_SLOT
                }
                held[event.keyCode] = Press(event.downTime, event.scanCode, next)
                next
            }
            KeyEvent.ACTION_UP -> held[event.keyCode]?.takeIf {
                // Android may report the most recent chord press on UP, even after it was released.
                it.scanCode == event.scanCode && (event.downTime == it.down || event.downTime == latestPressTime)
            }?.also { held.remove(event.keyCode) }?.index
            else -> null
        }?.also { lastKeyEventTime = event.eventTime }
    }

    companion object {
        const val DELETED_SLOT = -1
    }
}
