package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class FaceTfAutoStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val pending = ArrayDeque<Runnable>()
    private val io = Executor { pending.addLast(it) }
    private val file get() = File(folder.root, "profile")
    private var now = 1_800_000_000_000L

    private fun open(key: String = "config") = FaceTfAutoStore(io, { now }) { file to key }

    private fun drain() {
        while (pending.isNotEmpty()) pending.removeFirst().run()
    }

    @Test fun unsynchronisedCacheDoesNotPublishOrReplaceADatedProfile() {
        val existing = open()
        existing.save(longArrayOf(1))
        drain()
        val offline = FaceTfAutoStore(io, { null }) { file to "config" }
        drain()
        assertArrayEquals(longArrayOf(), offline.load())
        offline.save(longArrayOf(2))
        drain()
        assertArrayEquals(longArrayOf(2), offline.load())
        val restored = open()
        drain()
        assertArrayEquals(longArrayOf(1), restored.load())
    }

    @Test fun queuedReadAndWritesNeverDelayAccessOrOverwriteFresherSamples() {
        val first = open()
        assertNull(first.load())
        first.save(longArrayOf(1))
        assertFalse(file.exists())
        drain()
        val next = open()
        assertNull(next.load())
        val pendingSample = longArrayOf(2, 3)
        next.save(pendingSample)
        pendingSample.fill(9)
        next.load()!!.fill(8)
        pending.removeFirst().run()
        assertArrayEquals(longArrayOf(2, 3), next.load())
        next.save(longArrayOf(4, 5))
        drain()
        val restored = open()
        drain()
        assertArrayEquals(longArrayOf(4, 5), restored.load())
    }

    @Test fun cacheMissOnConfigChangeClockRollbackExpiryOrDamagedRecord() {
        val samples = LongArray(128) { it.toLong() }
        open().save(samples)
        drain()
        val valid = file.readBytes()
        val savedAt = now
        fun read(key: String = "config"): LongArray = open(key).also { drain() }.load()!!
        assertArrayEquals(samples, read())
        assertEquals(0, read("new-firmware").size)
        now = savedAt - 1
        assertEquals(0, read().size)
        now = savedAt + TimeUnit.DAYS.toMillis(8)
        assertEquals(0, read().size)
        now = savedAt
        for (bytes in listOf(
            valid.copyOf().also { it[12] = (it[12] + 1).toByte() },
            valid.dropLast(8).toByteArray(),
            valid + byteArrayOf(0),
            ByteArray(8192)
        )) {
            file.writeBytes(bytes)
            assertEquals(0, read().size)
        }
    }

    @Test fun failedStorageLeavesBoundedInMemorySelectionAvailable() {
        val store = FaceTfAutoStore(io, { now }) { throw SecurityException() }
        drain()
        assertEquals(0, store.load()!!.size)
        store.save(longArrayOf(7))
        store.save(LongArray(129))
        drain()
        assertArrayEquals(longArrayOf(7), store.load())
        assertFalse(file.exists())
    }

    @Test fun rejectingExecutorDoesNotBreakCaptureOrTeardown() {
        val executor = Executor { throw java.util.concurrent.RejectedExecutionException() }
        val store = FaceTfAutoStore(executor, { now }) { file to "key" }
        assertEquals(0, store.load()!!.size)
        store.save(longArrayOf(9))
        assertArrayEquals(longArrayOf(9), store.load())
    }
}
