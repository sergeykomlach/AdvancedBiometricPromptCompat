package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession

private const val MULTIPLE_FACES_HINT_DELAY_MS = 250L

internal enum class FaceCaptureGap { NO_FACE, AMBIGUOUS_FACES, MULTIPLE_FACES }

/** One capture attempt plus continuity epochs; a gap also invalidates in-flight inference. */
internal class FaceCaptureSession(val operation: SoftwareBiometricWorkSession) {
    private var generation = 0L
    private var framePending = false
    private var authenticationTicket: Long? = null
    private var captureGap: FaceCaptureGap? = null
    private var pendingGap: FaceCaptureGap? = null
    private var multipleFacesSinceMs: Long? = null

    @Synchronized fun acquireFrame(): Long? {
        multipleFacesSinceMs = null
        if (pendingGap == FaceCaptureGap.MULTIPLE_FACES) {
            // A clear frame cancels the queued hint even if the busy worker cannot process it.
            pendingGap = FaceCaptureGap.AMBIGUOUS_FACES
        }
        if (!operation.isActive || framePending || authenticationTicket != null) return null
        framePending = true
        captureGap = null
        return generation
    }

    fun enqueueDetectedFrame(
        detectedFaceCount: Int,
        singleFaceRequired: Boolean,
        nowMs: Long,
        onDiscontinuity: () -> Unit,
        submit: (Long) -> Unit
    ): Boolean {
        if (detectedFaceCount == 1 || (!singleFaceRequired && detectedFaceCount > 1)) return enqueueFrame(submit)
        val resetPending = if (detectedFaceCount > 1) pauseForMultipleFaces(nowMs) else discontinue()
        if (resetPending) onDiscontinuity()
        return false
    }

    /** Ownership of a submitted frame passes to the worker, including release of the slot. */
    fun enqueueFrame(submit: (Long) -> Unit): Boolean {
        val ticket = acquireFrame() ?: return false
        try {
            submit(ticket)
        } catch (error: Throwable) {
            releaseFrame()
            throw error
        }
        return true
    }

    @Synchronized fun discontinue(): Boolean {
        multipleFacesSinceMs = null
        return recordGap(FaceCaptureGap.NO_FACE)
    }

    @Synchronized private fun pauseForMultipleFaces(nowMs: Long): Boolean {
        val startedAt = multipleFacesSinceMs ?: nowMs.also { multipleFacesSinceMs = it }
        val gap = if (nowMs - startedAt >= MULTIPLE_FACES_HINT_DELAY_MS) {
            FaceCaptureGap.MULTIPLE_FACES
        } else FaceCaptureGap.AMBIGUOUS_FACES
        return recordGap(gap)
    }

    private fun recordGap(gap: FaceCaptureGap): Boolean {
        if (!operation.isActive || captureGap == gap) return false
        if (captureGap == null) generation++
        captureGap = gap
        val shouldScheduleReset = pendingGap == null
        pendingGap = gap
        return shouldScheduleReset
    }

    @Synchronized fun consumeDiscontinuity(): FaceCaptureGap? = pendingGap.also { pendingGap = null }

    @Synchronized fun reserveAuthentication(ticket: Long): Boolean {
        if (!owns(ticket) || authenticationTicket != null) return false
        authenticationTicket = ticket
        return true
    }

    @Synchronized fun completeAuthentication(ticket: Long): Boolean {
        if (authenticationTicket != ticket) return false
        authenticationTicket = null
        return generation == ticket && operation.complete()
    }

    @Synchronized fun releaseFrame() { framePending = false }
    @Synchronized fun owns(ticket: Long): Boolean = operation.isActive && generation == ticket

    @Synchronized fun <T> commit(ticket: Long, action: () -> T): T? =
        if (generation == ticket) operation.runIfActive(action) else null
}
