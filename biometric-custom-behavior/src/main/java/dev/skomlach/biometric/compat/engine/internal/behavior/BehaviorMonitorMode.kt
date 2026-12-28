package dev.skomlach.biometric.compat.engine.internal.behavior

import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.EditText
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.readOwnedAuthStatusWithDeadline
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.protection.A11yDetection

/** Monitoring is separate from [BehaviorMode] so it cannot become an authentication route. */
enum class BehaviorMonitorMode {
    CONTINUOUS_TYPING;

    /**
     * Start on the main thread after explicit consent and independent primary authentication.
     * Use a focused non-secret field. Never use for credentials, one-time codes or sensitive fields.
     * Forward hardware events to [ContinuousTypingSession.observe] without consuming them.
     * Close on opt-out, account change or session end. Focus loss also ends monitoring.
     */
    fun start(input: EditText, onSignal: (ContinuousTypingSignal) -> Unit): ContinuousTypingSession =
        ContinuousTypingSession(input, onSignal).also { it.start() }

    /**
     * Same consent, focus and lifetime requirements as [start]. Experimental 300-key baseline.
     * A probe may emit RECHECK early. CONSISTENT always requires all 300 subsequent presses.
     */
    fun startSequential(input: EditText, onSignal: (ContinuousTypingSignal) -> Unit): ContinuousTypingSession =
        ContinuousTypingSession(input, onSignal, sequential = true).also { it.start() }
}

/** One foreground session. No persisted profile, character buffer, text watcher or global listener. */
class ContinuousTypingSession internal constructor(
    input: EditText,
    onSignal: (ContinuousTypingSignal) -> Unit,
    sequential: Boolean
) : AutoCloseable {
    internal constructor(input: EditText, onSignal: (ContinuousTypingSignal) -> Unit) :
        this(input, onSignal, sequential = false)

    @Volatile private var field: EditText? = input
    private var callback: ((ContinuousTypingSignal) -> Unit)? = onSignal
    private val owner = Any()
    private val profile = ContinuousTypingProfile(sequential)
    private var keyboard: Int? = null

    /**
     * Read on the main thread at CONSISTENT or RECHECK. A borderline 300-key check
     * may use the immediately preceding 300 keys. Absent on sequential sessions,
     * during enrollment, after a new 50-key window or after close.
     * Advisory only. Never override the signal, unlock or extend a session on LOW.
     */
    val personalRisk: BehaviorRiskLevel?
        get() {
            check(Looper.myLooper() == Looper.getMainLooper())
            return profile.personalRisk
        }

    private var hardware: BehaviorInputSession? = null
    private var generation: Long? = null
    private val deadline = Runnable { unavailable() }
    private val focus = ViewTreeObserver.OnGlobalFocusChangeListener { _, next ->
        if (field !== next) unavailable()
    }
    private val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) unavailable() }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = unavailable()
    }

    // The next block may already have started when the previous block's last key is released.
    private val downs = LongArray(2 * ContinuousTypingProfile.KEYS)
    private val ups = LongArray(downs.size) { -1L }
    private var first = 0
    private var count = 0
    private var bootOffset = 0L

    /**
     * Call once at BASELINE_READY, after a separate primary confirmation for this visit.
     * Use increasing positive serials. The main-thread callback must synchronously consume
     * a fresh one-shot grant for this owner, keyboard session and purpose, without blocking.
     * A failed grant spends the serial and the visit. Never authorize enrollment from typing.
     */
    fun saveTrustedVisit(
        target: TrustedTypingProfile, ownerToken: Any, serial: Long, consumeConfirmation: () -> Boolean
    ): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        val session = hardware ?: return false
        val device = keyboard ?: return false
        fun valid() = hardware === session && field?.eligible() == true && count == 0 && session.complete &&
            generation == A11yDetection.settingsGeneration && !BiometricPromptCompat.hasDetectedRuntimeHooks() &&
            session.stillConnected(BehaviorMode.TYPING, BehaviorSource.HARDWARE)
        if (!valid()) return false
        return target.enroll(ownerToken, device, serial, profile) { consumeConfirmation() && valid() }
    }

    /**
     * Call on a fresh standard session before forwarding keys. A successful attachment
     * freezes enrollment and skips the 600-key baseline. On failure discard the session.
     * Close both session and profile when consent, owner or keyboard changes.
     */
    fun useTrustedProfile(target: TrustedTypingProfile, ownerToken: Any): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (field != null && keyboard == null && profile.bind(target, ownerToken)) return true
        close()
        return false
    }

    private fun EditText.eligible(): Boolean {
        if (!isAttachedToWindow || !isShown || !hasWindowFocus() || !hasFocus() || !isEnabled ||
            transformationMethod is PasswordTransformationMethod) return false
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE -> true
            else -> false
        }
    }

    internal fun start(
        background: (Runnable) -> Unit = ExecutorHelper::startOnBackground,
        main: (Runnable) -> Unit = ExecutorHelper::post
    ) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val view = checkNotNull(field)
        require(view.eligible()) { "A focused, non-secret text field is required" }
        check(CaptureInputOwnership.acquire(listOf(view), owner)) { "Behavior input already in use" }
        val context = view.context.applicationContext
        try {
            view.addOnAttachStateChangeListener(attachment)
            view.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
            view.viewTreeObserver.addOnWindowFocusChangeListener(windowFocus)
            readOwnedAuthStatusWithDeadline(background, main, { ExecutorHelper.postDelayed(it, 5000L) },
                ExecutorHelper::removeCallbacks, { field != null }, {
                    A11yDetection.trustedGeneration(context)
                }) { result ->
                val trusted = result.getOrNull()
                if (field == null) return@readOwnedAuthStatusWithDeadline
                if (!profile.active || trusted == null || trusted != A11yDetection.settingsGeneration ||
                    !view.eligible() || BiometricPromptCompat.hasDetectedRuntimeHooks()
                ) return@readOwnedAuthStatusWithDeadline unavailable()
                val session = BehaviorInputSession(context, SystemClock.uptimeMillis())
                if (!session.supports(BehaviorMode.TYPING, touchKeys = false)) {
                    return@readOwnedAuthStatusWithDeadline unavailable()
                }
                generation = trusted
                hardware = session
                callback?.invoke(ContinuousTypingSignal.READY)
            }
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    /** Observe once per event on the main thread. The host still dispatches the original event. */
    fun observe(event: KeyEvent) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val session = hardware ?: return
        if (!profile.acceptsDevice(event.deviceId)) return unavailable()
        if (field?.eligible() != true || generation != A11yDetection.settingsGeneration ||
            BiometricPromptCompat.hasDetectedRuntimeHooks()) return unavailable()
        if (event.keyCode == KeyEvent.KEYCODE_UNKNOWN || event.action == KeyEvent.ACTION_MULTIPLE) {
            return unavailable()
        }
        if (event.keyCode != KeyEvent.KEYCODE_SPACE && !event.isPrintingKey) return
        if (event.isCtrlPressed || event.isMetaPressed) return unavailable()
        val now = SystemClock.uptimeMillis()
        if (event.eventTime > now || now - event.eventTime > 2000L ||
            count > 0 && SystemClock.elapsedRealtime() - bootOffset - downs[first] >= ContinuousTypingProfile.WINDOW_MS
        ) return unavailable()
        val slot = session.keySlot(event, (first + count) % downs.size) ?: return unavailable()
        keyboard = event.deviceId
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (count >= downs.size) return unavailable()
            downs[slot] = event.eventTime
            if (count++ == 0) armDeadline()
        } else {
            if (slot !in ups.indices || ups[slot] != -1L) return unavailable()
            ups[slot] = event.eventTime
            drain(session)
        }
    }

    private fun armDeadline() {
        val now = SystemClock.uptimeMillis()
        bootOffset = SystemClock.elapsedRealtime() - now
        val delay = ContinuousTypingProfile.WINDOW_MS - (now - downs[first])
        ExecutorHelper.postDelayed(deadline, delay.coerceAtLeast(0L))
    }

    private fun drain(session: BehaviorInputSession) {
        val size = ContinuousTypingProfile.KEYS
        while (hardware === session && count >= size) {
            val end = first + size
            if ((first until end).any { ups[it] < 0L }) return
            if (!session.stillConnected(BehaviorMode.TYPING, BehaviorSource.HARDWARE)) return unavailable()
            val signal = profile.add(
                downs.copyOfRange(first, end), ups.copyOfRange(first, end))
            downs.fill(0L, first, end)
            ups.fill(-1L, first, end)
            count -= size
            first = end % downs.size
            ExecutorHelper.removeCallbacks(deadline)
            if (count > 0) armDeadline()
            if (!profile.active || signal == ContinuousTypingSignal.UNAVAILABLE) return unavailable()
            if (signal != null) callback?.invoke(signal)
        }
    }

    private fun unavailable() {
        val notify = callback
        close()
        notify?.invoke(ContinuousTypingSignal.UNAVAILABLE)
    }

    override fun close() {
        check(Looper.myLooper() == Looper.getMainLooper())
        val view = field ?: return
        field = null
        keyboard = null
        hardware = null
        callback = null
        generation = null
        downs.fill(0L)
        ups.fill(-1L)
        profile.clear()
        ExecutorHelper.removeCallbacks(deadline)
        view.removeOnAttachStateChangeListener(attachment)
        val observer = view.viewTreeObserver
        if (observer.isAlive) {
            observer.removeOnGlobalFocusChangeListener(focus)
            observer.removeOnWindowFocusChangeListener(windowFocus)
        }
        CaptureInputOwnership.release(listOf(view), owner)
    }
}
