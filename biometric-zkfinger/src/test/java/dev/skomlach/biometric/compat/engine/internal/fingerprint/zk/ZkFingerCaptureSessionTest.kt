package dev.skomlach.biometric.compat.engine.internal.fingerprint.zk

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ZkFingerCaptureSessionTest {
    @Test fun malformedCallbacksRetireOnlyTheOriginatingCaptureBeforeAnyMatch() {
        for (bad in listOf(null, byteArrayOf(), ByteArray(2049))) {
            val queue = ArrayDeque<() -> Unit>()
            val session = ZkFingerCaptureSession { queue.addLast(it) }
            var rejected = 0
            val extracted = session.bindTemplate(onInvalid = { rejected++; session.stopCapture() }) {
                fail("Malformed capture reached matching")
            }
            extracted(bad)
            extracted(byteArrayOf(1))
            while (queue.isNotEmpty()) queue.removeFirst().invoke()
            assertEquals(1, rejected)
            val fresh = ZkFingerCaptureSession { it() }
            fresh.bindTemplate { assertEquals(2048, it.size) }(ByteArray(2048))
            assertTrue(fresh.isActive)
        }
    }

    @Test fun persistedAndMergedLengthsAreBoundedWithoutPaddingShortCaptures() {
        assertFalse(ZkTemplate.validSize(-1))
        assertFalse(ZkTemplate.validSize(0))
        assertFalse(ZkTemplate.validSize(2049))
        assertThrows(IllegalArgumentException::class.java) {
            ZkTemplate.decode("a".repeat(2733)) { error("Oversize record decoded") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZkTemplate.decode("a=bc") { error("Malformed record decoded") }
        }
        for (size in listOf(0, 2049)) assertThrows(IllegalArgumentException::class.java) {
            ZkTemplate.decode("aaaa") { ByteArray(size) }
        }
        for (size in listOf(257, 2048)) {
            val bytes = ByteArray(size)
            val encoded = java.util.Base64.getEncoder().encodeToString(bytes)
            assertArrayEquals(bytes, ZkTemplate.decode(encoded) { java.util.Base64.getDecoder().decode(it) })
        }
    }

    @Test fun cancellationRevokesDeliveryWhileAnAdmittedCommitIsBlocked() {
        val session = ZkFingerCaptureSession { it() }
        val enteredCommit = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val results = ArrayDeque<() -> Unit>()
        var delivered = false
        session.postCallback({ results.addLast(it) }, terminal = true) { delivered = true }
        val worker = Thread { session.commit {
            enteredCommit.countDown()
            check(releaseCommit.await(5, TimeUnit.SECONDS))
        } }
        val cancel = Thread { session.invalidate(); canceled.countDown() }
        worker.start()
        try {
            assertTrue(enteredCommit.await(5, TimeUnit.SECONDS))
            cancel.start()
            assertTrue("Cancellation waited for the worker's commit", canceled.await(2, TimeUnit.SECONDS))
            results.removeFirst().invoke()
            assertFalse(delivered)
        } finally {
            releaseCommit.countDown()
            worker.join(5_000)
            cancel.join(5_000)
        }
        assertNull(session.commit { error("must not accept another commit") })
    }

    @Test fun canceledNativeResultCannotCommitEnrollmentOrLockout() {
        val session = ZkFingerCaptureSession { it() }
        val enteredNative = java.util.concurrent.CountDownLatch(1)
        val finishNative = java.util.concurrent.CountDownLatch(1)
        val writes = mutableListOf<String>()
        val worker = Thread {
            session.post {
                enteredNative.countDown()
                check(finishNative.await(5, java.util.concurrent.TimeUnit.SECONDS))
                session.commit { writes += "template"; writes += "lockout" }
            }
        }
        worker.start()
        try {
            assertTrue(enteredNative.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(session.invalidate())
        } finally { finishNative.countDown() }
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertTrue(writes.isEmpty())
    }

    @Test fun activeCommitReturnsItsResultAndCancellationRejectsLaterCommits() {
        val session = ZkFingerCaptureSession { it() }
        assertEquals("saved", session.commit { "saved" })
        session.invalidate()
        assertNull(session.commit { error("must not mutate retired session") })
    }

    @Test
    fun `registered vendor callbacks stay bound when the manager replaces its session`() {
        val queue = ArrayDeque<() -> Unit>()
        val events = mutableListOf<String>()
        var current = ZkFingerCaptureSession { queue.addLast(it) }
        val extracted = current.bindTemplate { events += "old template" }
        val error = current.bind<Int> { events += "old error" }
        val permission = current.bind<String> { events += "old permission" }
        current.invalidate()
        current = ZkFingerCaptureSession { queue.addLast(it) }
        extracted(byteArrayOf(1))
        error(42)
        permission("device")
        current.bindTemplate { events += "new template" }(byteArrayOf(2))
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertEquals(listOf("new template"), events)
    }

    @Test
    fun `vendor buffer is copied before the callback returns`() {
        val queue = ArrayDeque<() -> Unit>()
        val session = ZkFingerCaptureSession { queue.addLast(it) }
        val buffer = byteArrayOf(1, 2, 3)
        var result: ByteArray? = null
        session.postTemplate(buffer) { result = it }
        buffer.fill(0)
        queue.removeFirst().invoke()
        assertArrayEquals(byteArrayOf(1, 2, 3), result)
    }

    @Test
    fun `queued templates and errors from a retired session cannot affect its replacement`() {
        val queue = ArrayDeque<() -> Unit>()
        val events = mutableListOf<String>()
        val old = ZkFingerCaptureSession { queue.addLast(it) }
        old.postTemplate(byteArrayOf(1)) { events += "old template" }
        old.post { events += "old error" }
        assertTrue(old.invalidate())
        assertFalse(old.invalidate())
        val next = ZkFingerCaptureSession { queue.addLast(it) }
        next.postTemplate(byteArrayOf(2)) { events += "new template" }
        old.post { events += "late callback" }
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertEquals(listOf("new template"), events)
        assertTrue(next.isActive)
    }

    @Test
    fun `cancelled session never opens native resources from a queued permission grant`() {
        val queue = ArrayDeque<() -> Unit>()
        var opened = false
        val session = ZkFingerCaptureSession { queue.addLast(it) }
        session.post { opened = true }
        session.invalidate()
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertFalse(opened)
    }
}
