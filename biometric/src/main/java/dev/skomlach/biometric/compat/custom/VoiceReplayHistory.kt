package dev.skomlach.biometric.compat.custom

import android.os.SystemClock
import androidx.annotation.RestrictTo

/** One process-local history per provider. No PCM data or fingerprints are persisted. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
class VoiceReplayHistory(private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime) {
    private val recent = mutableMapOf<Long, Long>()

    /** Admit the entire batch or none of it. Re-enrollment may refresh a previous recording. */
    @Synchronized
    fun admit(fingerprints: List<Long?>, isEnrollment: Boolean): Boolean {
        val batch = fingerprints.filterNotNull().toSet()
        if (batch.isEmpty() || batch.size != fingerprints.size) return false
        val now = elapsedRealtime()
        if (now < 0L || recent.values.any { it > now }) return false
        recent.entries.removeAll { now - it.value >= WINDOW_MS }
        if (!isEnrollment && batch.any(recent::containsKey)) return false
        // Never evict a live entry to make room for another request.
        if (recent.size + batch.count { it !in recent } > MAX_ENTRIES) return false
        batch.forEach { recent[it] = now }
        return true
    }

    private companion object {
        const val WINDOW_MS = 30_000L
        const val MAX_ENTRIES = 256
    }
}
