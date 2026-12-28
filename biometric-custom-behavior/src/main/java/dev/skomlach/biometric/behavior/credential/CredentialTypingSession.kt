package dev.skomlach.biometric.behavior.credential

import android.os.SystemClock
import android.widget.EditText
import androidx.annotation.MainThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * One entry, confined to the main thread. Forward accepted changes only. Do not mix a
 * field subscription with manual notifications. Any correction invalidates this sample,
 * but the application can still verify the credential according to its normal policy.
 */
@MainThread
class CredentialTypingSession internal constructor(
    private val guard: CredentialGuard,
    internal val channel: CredentialChannel,
    private var key: String
) : AutoCloseable {
    private enum class Phase { INPUT, READING, ASSESSED, CLOSED }
    private var phase = Phase.INPUT
    private val times = LongArray(CredentialRhythm.MAX_EVENTS)
    private val holds = LongArray(times.size)
    private var count = 0
    private var invalid = false
    private var binding: CredentialFields? = null
    private var deadline = Long.MAX_VALUE
    private var started = SystemClock.uptimeMillis()
    private var sample: DoubleArray? = null
    private var snapshot: String? = null

    /** One editor or an ordered group of 4–6 one-character PIN fields. Close the returned
     * subscription to release the whole attempt. Existing listeners and IME settings stay intact. */
    fun bind(vararg fields: EditText): AutoCloseable {
        check(phase == Phase.INPUT && binding == null && count == 0)
        val group = CredentialFields(this, fields.toList())
        if (channel.digits != 0) key = guard.key(channel, cells = true)
        binding = group
        return this
    }

    fun acceptedPress() {
        require(channel.digits > 0)
        if (binding != null) invalidate() else record(guard.clock())
    }

    fun acceptedDelete() = invalidate()

    /** Call on autofill, paste, composition, input-source change or other ambiguous origin. */
    fun excludeFromMatching() = invalidate()

    /** Supply numbers from onTextChanged, never the character sequence. */
    fun onEdit(start: Int, removed: Int, added: Int) {
        require(channel == CredentialChannel.EDITOR)
        if (binding != null) invalidate() else append(start, removed == 0 && added == 1)
    }

    /** Supply already paired physical events in press order from one keyboard (uptime ms). */
    fun physicalPress(downMs: Long, upMs: Long) {
        require(channel == CredentialChannel.HARDWARE)
        val now = SystemClock.uptimeMillis()
        if (downMs < started || upMs <= downMs || upMs > now || now - upMs > 2_000) invalidate()
        else record(downMs, upMs - downMs)
    }

    internal fun append(position: Int, appended: Boolean) {
        if (!appended || position != count) invalidate() else record(guard.clock())
    }

    private fun record(time: Long, duration: Long = 0) {
        if (phase != Phase.INPUT || !current() || count == times.size ||
            count > 0 && (time <= times[count - 1] || time - times.first() > 30_000)) {
            invalidate()
            return
        }
        if (invalid) return
        if (count == 0) deadline = guard.clock() + 30_000
        times[count] = time
        holds[count++] = duration
    }

    internal fun invalidate() {
        if (phase != Phase.INPUT) close()
        invalid = true
        wipe()
    }

    /** Only after a complete host-side clear. A bound form must start a new subscription. */
    fun reset() {
        check(phase == Phase.INPUT && binding == null)
        wipe()
        invalid = false
        started = SystemClock.uptimeMillis()
        deadline = Long.MAX_VALUE
    }

    private fun wipe() {
        times.fill(0)
        holds.fill(0)
        count = 0
    }

    private fun current(): Boolean = phase != Phase.CLOSED && guard.current(this) &&
        phase != Phase.CLOSED && guard.clock() <= deadline

    /** Freeze input and return timing evidence only. The host owns all authentication decisions. */
    suspend fun finish(): CredentialAssessment {
        check(phase == Phase.INPUT)
        phase = Phase.READING
        val eligible = current()
        val features = if (!invalid && eligible) CredentialRhythm.features(channel, times, holds, count) else null
        wipe()
        if (eligible) deadline = guard.clock() + 60_000
        var complete = false
        try {
            currentCoroutineContext().ensureActive()
            val stored = if (features == null) null else guard.readProfile(channel, key)
            if (!eligible || !current()) return CredentialAssessment(CredentialStatus.UNAVAILABLE, 0, isStale = true)
            val status = when {
                features == null -> CredentialStatus.INVALID_INPUT
                stored == null -> CredentialStatus.UNAVAILABLE
                else -> stored.second.assess(features)
            }
            if (status == CredentialStatus.LEARNING) {
                sample = features
                snapshot = stored?.first
            }
            phase = Phase.ASSESSED
            complete = true
            return CredentialAssessment(status, stored?.second?.visits ?: 0)
        } finally {
            if (features !== sample) features?.fill(0.0)
            if (!complete) close()
        }
    }

    /**
     * The host explicitly confirms one trusted enrollment visit after independent authentication.
     * Only a current LEARNING sample can be saved. Close the session on failure or cancellation.
     */
    suspend fun confirmTrusted(): Boolean {
        if (phase != Phase.ASSESSED) return false
        if (!current()) {
            close()
            return false
        }
        val features = sample ?: return false
        val expected = snapshot
        sample = null
        close()
        return try {
            withContext(Dispatchers.IO) {
                val operation = currentCoroutineContext()
                synchronized(guard.store) {
                    operation.ensureActive()
                    if (guard.revoked || guard.store.read(key) != expected) false else {
                        val updated = CredentialRhythm.decode(channel, expected).add(features)
                        operation.ensureActive()
                        guard.store.write(key, updated.encode())
                        true
                    }
                }
            }
        } finally {
            features.fill(0.0)
        }
    }

    override fun close() {
        phase = Phase.CLOSED
        binding?.close()
        binding = null
        sample?.fill(0.0)
        sample = null
        snapshot = null
        wipe()
    }
}
