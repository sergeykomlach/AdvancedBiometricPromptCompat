package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession

/** One capture attempt plus continuity epochs; a gap also invalidates in-flight inference. */
internal class FaceCaptureSession(val operation: SoftwareBiometricWorkSession) {
    private var generation = 0L
    private var framePending = false
    private var authenticationTicket: Long? = null
    private var inCaptureGap = false
    private var resetPending = false

    @Synchronized fun acquireFrame(): Long? {
        if (!operation.isActive || framePending || authenticationTicket != null) return null
        framePending = true
        inCaptureGap = false
        return generation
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
        if (!operation.isActive || inCaptureGap) return false
        inCaptureGap = true
        generation++
        if (resetPending) return false
        resetPending = true
        return true
    }

    @Synchronized fun consumeDiscontinuity(): Boolean {
        if (!resetPending) return false
        resetPending = false
        return true
    }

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
