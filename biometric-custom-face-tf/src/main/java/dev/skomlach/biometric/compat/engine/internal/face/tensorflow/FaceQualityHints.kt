package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

/** Worker-local. Only persistent quality issues should interrupt the user or a screen reader. */
internal class FaceQualityHints {
    private var pending = 0
    private var since = 0L
    private var streak = 0L
    private var shown = 0
    private var shownAt = 0L

    fun shouldShow(hint: Int, now: Long): Boolean {
        if (pending == 0) streak = now
        if (pending != hint) {
            pending = hint
            since = now
        }
        // Even if two quality issues keep alternating, offer a current hint within a second.
        if (now - since < 300L && now - streak < 1000L) return false
        val interval = if (shown == hint) 2000L else 750L
        if (shown != 0 && now - shownAt < interval) return false
        shown = hint
        shownAt = now
        streak = now
        return true
    }

    fun interrupt() {
        pending = 0
    }

    fun clear() {
        interrupt()
        shown = 0
    }
}
