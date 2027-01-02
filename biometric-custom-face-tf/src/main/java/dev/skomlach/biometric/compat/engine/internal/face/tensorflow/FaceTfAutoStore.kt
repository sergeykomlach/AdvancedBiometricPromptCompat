package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import dev.skomlach.common.network.TrustedTimeProvider
import android.content.Context
import android.os.Build
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Advisory timings only. Package lookup and cache I/O never run on a capture or inference thread. */
internal class FaceTfAutoStore(
    private val io: Executor,
    private val clock: () -> Long?,
    resolve: () -> Pair<File, String>
) {
    constructor(context: Context, config: EffectiveTensorFlowFaceConfig) : this(
        cacheIo, TrustedTimeProvider::serverTimeMillisOrNull, {
            val app = context.applicationContext
            // Updating the host APK also replaces the bundled models, LiteRT and native libraries.
            @Suppress("DEPRECATION")
            val update = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            val key = listOf(
                "v3", Build.FINGERPRINT, update,
                config.recognitionCpuThreads, config.antiSpoofingCpuThreads,
                config.antiSpoofingEnabled, config.antiSpoofingOnAuthentication,
                config.antiSpoofingMode, config.antiSpoofingFrameStride, config.antiSpoofingWarmupMatches
            ).joinToString("|")
            File(app.cacheDir, "facetf-auto.bin") to key
        }
    )

    private val current = AtomicReference<LongArray?>()
    private var target: Pair<File, String>? = null // Owned exclusively by the serial I/O queue.

    init {
        enqueue {
            val saved = try {
                val (file, key) = resolve().also { target = it }
                read(file, key)
            } catch (_: Exception) {
                null
            }
            // A first session can finish before the cache becomes available.
            current.compareAndSet(null, saved ?: LongArray(0))
        }
    }

    fun load(): LongArray? = current.get()?.copyOf()

    private fun enqueue(task: Runnable) {
        try {
            io.execute(task)
        } catch (_: RuntimeException) {
            // Even failure to start an I/O thread must not affect capture or teardown.
            current.compareAndSet(null, LongArray(0))
        }
    }

    fun save(snapshot: LongArray) {
        if (snapshot.size > MAX_VALUES) return
        val values = snapshot.copyOf()
        current.set(values)
        enqueue {
            val (file, key) = target ?: return@enqueue
            if (current.get() !== values) return@enqueue
            try {
                val body = ByteBuffer.allocate((1 + values.size) * Long.SIZE_BYTES)
                body.putLong(clock() ?: return@enqueue)
                for (value in values) body.putLong(value)
                val temp = File.createTempFile("facetf-auto-", ".tmp", file.parentFile)
                try {
                    temp.writeBytes(body.array() + checksum(key, body.array()))
                    temp.renameTo(file)
                } finally {
                    temp.delete()
                }
            } catch (_: Exception) {
                // Storage pressure or eviction must not invalidate the in-memory choice.
            }
        }
    }

    private fun read(file: File, key: String): LongArray? {
        val size = file.length() - HASH_BYTES
        if (size !in 8L..(1L + MAX_VALUES) * Long.SIZE_BYTES || size % Long.SIZE_BYTES != 0L) return null
        val bytes = ByteArray(size.toInt())
        val hash = ByteArray(HASH_BYTES)
        DataInputStream(file.inputStream()).use { input ->
            input.readFully(bytes)
            input.readFully(hash)
            if (input.read() != -1 || !checksum(key, bytes).contentEquals(hash)) return null
        }
        val body = ByteBuffer.wrap(bytes)
        val savedAt = body.long
        val now = clock() ?: return null
        if (savedAt !in (now - TimeUnit.DAYS.toMillis(7))..now) return null
        return LongArray(body.remaining() / Long.SIZE_BYTES) { body.long }
    }

    private fun checksum(key: String, bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { update(key.toByteArray()) }.digest(bytes)

    private companion object {
        const val MAX_VALUES = 128
        const val HASH_BYTES = 32
        val cacheIo = ThreadPoolExecutor(
            0, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue(),
            ThreadFactory { task -> Thread(task, "FaceTfAutoCache").apply { isDaemon = true } }
        )
    }
}
