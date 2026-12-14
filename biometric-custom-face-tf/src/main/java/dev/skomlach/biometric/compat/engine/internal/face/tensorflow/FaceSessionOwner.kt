package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import java.util.concurrent.Executor

/** Ownership lasts until result delivery or cancellation, not merely until camera close. */
internal class FaceSessionOwner {
    private var operation: SoftwareBiometricWorkSession? = null
    private var cancel: (() -> Unit)? = null
    private var enrollmentId: String? = null

    @Synchronized fun claim(next: SoftwareBiometricWorkSession, enrollmentId: String? = null, cancelNext: () -> Unit) {
        cancel?.invoke()
        operation = next
        this.enrollmentId = enrollmentId
        cancel = cancelNext
    }

    @Synchronized fun release(expected: SoftwareBiometricWorkSession) {
        if (operation === expected) {
            operation = null
            enrollmentId = null
            cancel = null
        }
    }

    /** Queue the reset on the serial face worker before a replacement can enqueue its capture. */
    @Synchronized fun completeAuthentication(
        session: FaceCaptureSession, ticket: Long, worker: Executor, afterSuccess: Runnable
    ): Boolean {
        if (operation !== session.operation || !session.completeAuthentication(ticket)) return false
        worker.execute(afterSuccess)
        return true
    }

    @Synchronized fun revokeEnrollment(id: String) {
        if (enrollmentId == id) revoke {}
    }

    @Synchronized fun revoke(remove: () -> Unit) {
        val cancelCurrent = cancel
        operation = null
        enrollmentId = null
        cancel = null
        cancelCurrent?.invoke()
        // Invalidation waits for an in-flight commit. Keep replacement out until
        // persistence has been updated, including when another manager removes it.
        remove()
    }

    @Synchronized fun owns(expected: SoftwareBiometricWorkSession): Boolean = operation === expected
}
