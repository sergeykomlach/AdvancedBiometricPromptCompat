package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ZkFingerOperationOwnerTest {
    @Test fun removeDuringNativeWorkRejectsLaterCommitAndResult() {
        val owner = ZkFingerOperationOwner()
        val callbacks = ArrayDeque<() -> Unit>()
        val templates = mutableSetOf("old")
        var successes = 0
        val session = checkNotNull(owner.tryStart { ZkFingerCaptureSession { it() } })
        val enteredNative = CountDownLatch(1)
        val finishNative = CountDownLatch(1)
        val worker = Thread {
            session.post {
                enteredNative.countDown()
                check(finishNative.await(5, TimeUnit.SECONDS))
                session.commit { templates.add("new") }
                session.postCallback({ callbacks.addLast(it) }, terminal = true) { successes++ }
            }
        }
        worker.start()
        try {
            assertTrue(enteredNative.await(5, TimeUnit.SECONDS))
            owner.revoke { templates.clear() }
        } finally { finishNative.countDown() }
        worker.join(5_000)
        assertFalse(worker.isAlive)
        while (callbacks.isNotEmpty()) callbacks.removeFirst().invoke()
        assertTrue(templates.isEmpty())
        assertEquals(0, successes)
    }

    @Test fun removeRevokesSuccessAlreadyQueuedBeforeNativeCleanup() {
        val owner = ZkFingerOperationOwner()
        val queue = ArrayDeque<() -> Unit>()
        var successes = 0
        val session = checkNotNull(owner.tryStart { ZkFingerCaptureSession { it() } })
        session.postCallback({ queue.addLast(it) }, terminal = true) { successes++ }
        session.stopCapture()
        owner.revoke { }
        queue.removeFirst().invoke()
        assertEquals(0, successes)
    }

    @Test fun ordinaryNativeCleanupPreservesExactlyOneTerminalDelivery() {
        val session = ZkFingerCaptureSession { it() }
        val queue = ArrayDeque<() -> Unit>()
        var terminalResults = 0
        repeat(2) {
            session.postCallback({ queue.addLast(it) }, terminal = true) { terminalResults++ }
        }
        session.stopCapture()
        assertNull(session.commit { error("capture is stopped") })
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertEquals(1, terminalResults)
        assertFalse(session.invalidate())
    }

    @Test fun removeBeforeQueuedAuthenticationStartsCannotBeUndoneByThatStart() {
        val owner = ZkFingerOperationOwner()
        val nativeQueue = ArrayDeque<() -> Unit>()
        var starts = 0
        val session = checkNotNull(owner.tryStart { ZkFingerCaptureSession { nativeQueue.addLast(it) } })
        session.post { starts++ }
        owner.revoke { }
        while (nativeQueue.isNotEmpty()) nativeQueue.removeFirst().invoke()
        assertEquals(0, starts)
    }

    @Test fun replacementManagerAndLateReleaseCannotRevokeNewOperation() {
        val owner = ZkFingerOperationOwner()
        var cancellations = 0
        val old = checkNotNull(owner.tryStart { ZkFingerCaptureSession(onInvalidated = { cancellations++ }) { it() } })
        val next = checkNotNull(owner.tryStart { ZkFingerCaptureSession { it() } })
        owner.release(old)
        assertFalse(old.isActive)
        assertTrue(next.isActive)
        owner.revoke { }
        assertFalse(next.isActive)
        assertEquals(1, cancellations)
    }

    @Test fun blockedDeletionDeniesNewAdmissionWithoutHoldingTheOwnerMonitor() {
        val owner = ZkFingerOperationOwner()
        val old = checkNotNull(owner.tryStart { ZkFingerCaptureSession { it() } })
        val removalStarted = CountDownLatch(1)
        val finishRemoval = CountDownLatch(1)
        val removal = Thread {
            owner.revoke {
                removalStarted.countDown()
                check(finishRemoval.await(5, TimeUnit.SECONDS))
            }
        }
        removal.start()
        try {
            assertTrue(removalStarted.await(5, TimeUnit.SECONDS))
            assertFalse(old.isActive)
            val observed = CountDownLatch(1)
            var admitted: ZkFingerCaptureSession? = null
            Thread {
                owner.release(old)
                admitted = owner.tryStart { ZkFingerCaptureSession { it() } }
                observed.countDown()
            }.start()
            assertTrue(observed.await(2, TimeUnit.SECONDS))
            assertNull(admitted)
        } finally {
            finishRemoval.countDown()
            removal.join(5_000)
        }
        assertFalse(removal.isAlive)
        assertNotNull(owner.tryStart { ZkFingerCaptureSession { it() } })
    }
}
