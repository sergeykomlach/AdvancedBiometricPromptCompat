package dev.skomlach.common.network

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import androidx.annotation.RestrictTo
import androidx.annotation.WorkerThread
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.misc.ExecutorHelper
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class ServerTime(val utc: Long, val elapsed: Long, val boot: Int, val delta: Long) {
    fun restore(currentBoot: Int, ticks: Long): ServerTime {
        // After a known reboot only the new uptime is provable. With unknown boot identity,
        // the positive elapsed difference is a lower bound in either case.
        val elapsedSinceSample = if (boot >= 0 && currentBoot >= 0 && currentBoot != boot) {
            ticks
        } else {
            (ticks - elapsed).coerceAtLeast(0L)
        }
        return ServerTime(utc + elapsedSinceSample, ticks, currentBoot, delta)
    }
}

internal fun readServerDate(readLine: () -> String): Long? {
    var date: String? = null
    var remaining = 16_384
    repeat(64) {
        val line = readLine()
        remaining -= line.length + 2
        if (remaining < 0) return null
        if (line.isEmpty()) {
            val value = date ?: return null
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val parsed = format.parse(value, ParsePosition(0)) ?: return null
            return parsed.time.takeIf { format.format(parsed) == value && it in VALID_UTC }
        }
        when (line.substringBefore(':').lowercase(Locale.ROOT)) {
            "date" -> {
                if (date != null) return null
                date = line.substringAfter(':').trim()
            }
            "age" -> if (line.substringAfter(':').trim() != "0") return null
        }
    }
    return null
}

private val VALID_UTC = 1_577_836_800_000L..4_102_444_799_999L // 2020–2099
private val STORAGE_RETRY_DELAYS = longArrayOf(1_000L, 4_000L, 16_000L)

/** UTC from the existing HTTPS monitor. Security timers never use calendar time for expiry. */
object TrustedTimeProvider {
    private val clock = TrustedClock({ AndroidContext.appContext }) {
        if (LibraryNetworkPolicy.networkEnabled) runCatching { Connection.networkState }
    }

    @WorkerThread
    fun nowMillis(): Long = clock.nowMillis()

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    @RequiresApi(26)
    fun localTime(): LocalTime? = clock.currentTimeOrNull()?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime()
    }

    @JvmSynthetic
    internal fun currentTimeOrNull() = clock.currentTimeOrNull()
    internal fun initialize() = clock.initialize()
    internal fun needsSample() = clock.needsSample()
    internal fun accept(utc: Long, isCurrent: () -> Boolean) = clock.accept(utc, isCurrent)

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun putTimer(editor: SharedPreferences.Editor, key: String, duration: Long, storeStart: Boolean = false) =
        clock.putTimer(editor, key, duration, storeStart)

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun timerActive(prefs: SharedPreferences, key: String, timestamp: Long, duration: Long): Boolean =
        clock.timerActive(prefs, key, timestamp, duration)
}

internal class TrustedClock(
    private val context: () -> Context,
    private val scheduleStorage: (Runnable, Long) -> Unit = { task, delay -> ExecutorHelper.startOnBackground(task, delay) },
    private val startMonitor: () -> Unit
) {
    @Volatile private var anchor: ServerTime? = null
    @Volatile private var boot = -1
    @Volatile private var initialized = false
    @Volatile private var firstUse = false
    private val starting = AtomicBoolean()
    @Volatile private var nextSample = 0L
    private val storage by lazy {
        AtomicFile(File(context().noBackupFilesDir, "biometric-server-time-v1"))
    }

    // Cache clients run on workers. Restore a saved sample before allowing first-use wall time.
    @WorkerThread
    fun nowMillis(): Long {
        if (!initialized) initialize()
        return checkNotNull(currentTimeOrNull()) { "Time storage unavailable" }
    }

    fun currentTimeOrNull(): Long? {
        if (!initialized) {
            if (starting.compareAndSet(false, true)) {
                ExecutorHelper.startOnBackground {
                    try {
                        initialize()
                    } finally {
                        starting.set(false)
                    }
                }
            }
            return null
        }
        val sample = anchor ?: return if (firstUse) System.currentTimeMillis() else null
        return sample.utc + (SystemClock.elapsedRealtime() - sample.elapsed)
    }

    // Called on a worker before device cache and biometric initialization.
    internal fun initialize() {
        restore()
        // The host's network policy also applies to automatic time synchronization.
        if (initialized) startMonitor()
    }

    @Synchronized
    internal fun restore() {
        if (initialized || !loadBoot()) return
        restoreSample(0)
        initialized = true
    }

    private fun loadBoot(): Boolean {
        val context = runCatching { context() }.getOrNull() ?: return false
        boot = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }
            .getOrDefault(-1)
        return true
    }

    @Synchronized
    private fun restoreSample(attempt: Int) {
        // A live HTTPS sample always supersedes a queued disk read.
        if (anchor != null) return
        val saved = try {
            readSample()
        } catch (_: EOFException) {
            return // Truncated records cannot be restored.
        } catch (error: Exception) {
            if (error is FileNotFoundException && sampleMissing()) {
                firstUse = true
                return
            }
            val delay = STORAGE_RETRY_DELAYS.getOrNull(attempt) ?: return
            scheduleStorage(Runnable { restoreSample(attempt + 1) }, delay)
            return
        }
        if (saved.utc in VALID_UTC && saved.elapsed >= 0) {
            anchor = saved.restore(boot, SystemClock.elapsedRealtime())
        }
    }

    private fun sampleMissing(): Boolean = runCatching {
        val file = storage.baseFile
        val directory = file.parentFile ?: return false
        directory.isDirectory && directory.canRead() && directory.canExecute() &&
            !file.exists() && !File("${file.path}.bak").exists() && !File("${file.path}.new").exists()
    }.getOrDefault(false)

    private fun readSample() = DataInputStream(storage.openRead()).use {
        ServerTime(it.readLong(), it.readLong(), it.readInt(), it.readLong())
    }

    internal fun needsSample() = SystemClock.elapsedRealtime() >= nextSample

    @Synchronized
    internal fun accept(utc: Long, isCurrent: () -> Boolean = { true }) {
        if (utc !in VALID_UTC || !needsSample()) return
        if (!initialized && !loadBoot()) return
        // The probe may have been revoked while waiting for storage or boot identity.
        if (!isCurrent()) return
        val ticks = SystemClock.elapsedRealtime()
        val sample = ServerTime(utc, ticks, boot, utc - System.currentTimeMillis())
        anchor = sample
        initialized = true
        nextSample = ticks + TimeUnit.HOURS.toMillis(1)
        scheduleStorage(Runnable { persist(sample, 0) }, 0L)
    }

    // Retry the same monotonic anchor even when connectivity has since been lost.
    @Synchronized
    private fun persist(sample: ServerTime, attempt: Int) {
        if (anchor !== sample) return
        try {
            val stream = storage.startWrite()
            try {
                DataOutputStream(stream).apply {
                    writeLong(sample.utc)
                    writeLong(sample.elapsed)
                    writeInt(sample.boot)
                    writeLong(sample.delta)
                    flush()
                }
                storage.finishWrite(stream)
            } catch (error: Exception) {
                storage.failWrite(stream)
                throw error
            }
            // AtomicFile may only log a failed rename. Verify the committed file, outside rollback.
            check(readSample() == sample) { "Server time was not persisted" }
        } catch (error: Exception) {
            val delay = STORAGE_RETRY_DELAYS.getOrNull(attempt)
            if (delay == null) {
                nextSample = 0L
                throw error
            }
            scheduleStorage(Runnable { persist(sample, attempt + 1) }, delay)
        }
    }

    private val timers by lazy { TimerSession(SystemClock.elapsedRealtime()) }

    // Keep an epoch marker for older clients. Never wait for storage or TLS on an auth callback.
    fun putTimer(editor: SharedPreferences.Editor, key: String, duration: Long, storeStart: Boolean = false) {
        val now = currentTimeOrNull()
        val timestamp = when {
            now == null -> Long.MAX_VALUE
            storeStart -> now
            else -> now + duration
        }
        timers.write(editor, key, timestamp, boot, SystemClock.elapsedRealtime(), duration)
    }

    fun timerActive(prefs: SharedPreferences, key: String, timestamp: Long, duration: Long): Boolean {
        if (timestamp == 0L) return false
        return timers.active(prefs.getString("$key.timer", null), timestamp, boot, SystemClock.elapsedRealtime(), duration)
    }
}

/** Same-boot time survives process death. Without boot identity only this process is a safe baseline. */
internal class TimerSession(private val started: Long) {
    private val id = UUID.randomUUID().toString()

    fun write(editor: SharedPreferences.Editor, key: String, timestamp: Long, boot: Int, ticks: Long, duration: Long) {
        editor.putLong(key, timestamp)
        editor.putString("$key.timer", "$timestamp:$boot:$ticks:$duration:$id")
    }

    fun active(record: String?, timestamp: Long, boot: Int, ticks: Long, duration: Long): Boolean {
        val fields = record?.split(':', limit = 6)
        if (fields != null && fields.first().toLongOrNull() == timestamp) {
            val savedBoot = fields.getOrNull(1)?.toIntOrNull()
            val sameBoot = boot >= 0 && savedBoot == boot
            val savedTicks = fields.getOrNull(2)?.toLongOrNull()
            if (savedTicks != null && savedTicks >= 0) {
                // The previous three-field format stored an absolute elapsed deadline.
                if (fields.size == 3 && sameBoot) return ticks < savedTicks
                if (fields.size == 5) {
                    val interval = fields[3].toLongOrNull()?.takeIf { it > 0 } ?: duration
                    if ((sameBoot || fields[4] == id) && ticks >= savedTicks) {
                        return ticks - savedTicks < interval
                    }
                    if (boot >= 0 && savedBoot != null && savedBoot >= 0 && savedBoot != boot) {
                        // The new boot cannot have started before the old lockout.
                        return ticks < interval
                    }
                    return ticks - started < interval
                }
            }
        }
        // Legacy epoch-only entries have no reliable start. Wait one bounded interval.
        return ticks - started < duration
    }
}
