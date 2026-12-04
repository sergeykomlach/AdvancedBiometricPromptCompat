package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

/** Shared by every manager because both templates and the vendor engine are process-wide. */
internal class ZkFingerOperationOwner {
    private var current: ZkFingerCaptureSession? = null
    private var removalsInProgress = 0

    @Synchronized
    fun tryStart(create: () -> ZkFingerCaptureSession): ZkFingerCaptureSession? {
        if (removalsInProgress != 0) return null
        current?.invalidate()
        return create().also { current = it }
    }

    fun revoke(remove: () -> Unit) {
        synchronized(this) {
            removalsInProgress++
            val retired = current
            current = null
            try {
                retired?.invalidate()
            } catch (error: Throwable) {
                removalsInProgress--
                throw error
            }
        }
        try {
            // Storage and native cleanup can take time. Admission stays closed without
            // making the UI or a terminal callback wait for the deletion monitor.
            remove()
        } finally {
            synchronized(this) { removalsInProgress-- }
        }
    }

    @Synchronized
    fun release(session: ZkFingerCaptureSession) {
        if (current === session) current = null
    }
}
