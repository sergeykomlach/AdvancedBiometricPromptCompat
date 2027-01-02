package dev.skomlach.common.network

import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import android.os.SystemClock
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrustedTimeProviderTest {
    @Test fun sameBootUsesElapsedDifferenceAndNewBootUsesOnlyNewUptime() {
        val saved = ServerTime(1_700_000_000_000, 500, 7, 30_000)
        assertEquals(1_700_000_000_100, saved.restore(7, 600).utc)
        assertEquals(saved.utc + 800, saved.restore(8, 800).utc)
        assertEquals(saved.utc, saved.restore(8, 0).utc)
        assertEquals(saved.utc, saved.restore(-1, 100).utc)
        assertEquals(saved.utc + 300, saved.copy(boot = -1).restore(8, 800).utc)
    }

    @Test fun acceptsOnlyFreshWellFormedResponseDates() {
        val date = "Tue, 14 Nov 2023 22:13:20 GMT"
        fun parse(vararg headers: String): Long? {
            val lines = (headers.toList() + "").iterator()
            return readServerDate { lines.next() }
        }
        assertEquals(1_700_000_000_000L, parse("date: $date", "Age: 0"))
        assertNull(parse("Date: $date", "Age: 15"))
        assertNull(parse("Date: $date", "Date: $date"))
        assertNull(parse("Date: $date invalid"))
        assertNull(parse("Date: Tue, 31 Feb 2023 22:13:20 GMT"))
        assertNull(parse("Content-Length: 0"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class OfflineTimerTest {
    @Test fun rebootUsesPersistedOffsetOnceThenTracksElapsedTimeUntilResync() {
        val app = RuntimeEnvironment.getApplication()
        val utc = 1_900_000_000_000L
        for (offset in listOf(-45_678L, 0L, 12_345L)) {
            var wall = utc - offset
            fun restart() = TrustedClock({ app }, { task, _ -> task.run() }, { wall }) {}
            Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
            restart().accept(utc)
            wall += 86_400_000L
            assertEquals(utc, restart().nowMillis())
            Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
            val offline = restart()
            val expected = utc + 86_400_000L
            assertEquals(expected, offline.serverTimeMillisOrNull())
            val grant = TrustedDeadline(15_000, offline)
            wall -= 172_800_000L
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            assertEquals(expected + 1_000, offline.nowMillis())
            assertEquals(14_000L, grant.remainingMillis())
            assertEquals(utc + SystemClock.elapsedRealtime(), restart().nowMillis())
            offline.accept(utc + 30_000)
            assertEquals(utc + 30_000, restart().nowMillis())
            assertEquals(0L, grant.remainingMillis())
        }
    }

    @Test fun exhaustedWriteRetriesKeepTheLiveSampleWithoutThrowing() {
        val app = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = throw IOException("Unavailable")
        }
        val pending = ArrayDeque<Runnable>()
        val time = TrustedClock({ context }, { task, _ -> pending.add(task) }) {}
        time.accept(1_900_000_000_000L)
        repeat(4) { pending.removeFirst().run() }
        assertTrue(pending.isEmpty())
        assertEquals(1_900_000_000_000L, time.nowMillis())
        assertTrue(time.needsSample())
    }

    @Test fun timeCorrectionsCannotExtendGrantsOrMixOfflineTicksWithUnixTime() {
        val app = RuntimeEnvironment.getApplication()
        val time = TrustedClock({ app }, { _, _ -> }) {}
        val offline = TrustedDeadline(15_000L, time)
        val utc = 1_900_000_000_000L
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        time.accept(utc)
        assertEquals(13_000L, offline.remainingMillis())
        val grant = TrustedDeadline(15_000L, time)
        assertEquals(utc, time.nowMillis())
        val awake = SystemClock.uptimeMillis()
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(15))
        assertEquals(awake, SystemClock.uptimeMillis())
        assertEquals(utc + 15_000L, time.nowMillis())
        assertEquals(0L, grant.remainingMillis())
        assertEquals(0L, offline.remainingMillis())
    }

    @Test fun calendarChangeCannotAlterTheServerEstimateAtAFixedElapsedInstant() {
        val time = TrustedClock({ RuntimeEnvironment.getApplication() }, { _, _ -> }) {}
        val utc = 1_900_000_000_000L
        time.accept(utc)
        val ticks = SystemClock.elapsedRealtime()
        // Robolectric advances elapsed time along with the calendar. Pin the input instant.
        assertTrue(SystemClock.setCurrentTimeMillis(utc + 86_400_000L))
        assertEquals(utc + 1_000L, time.utcAt(ticks + 1_000L))
    }

    @Test fun serverCanShortenAnExistingGrantButNeverExtendIt() {
        val app = RuntimeEnvironment.getApplication()
        val clock = TrustedClock({ app }, { _, _ -> }) {}
        val utc = 1_900_000_000_000L
        clock.accept(utc)
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
        val ahead = TrustedDeadline(15_000L, clock)
        clock.accept(utc + 3_615_000L)
        assertEquals(0L, ahead.remainingMillis())
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
        val behind = TrustedDeadline(15_000L, clock)
        clock.accept(utc)
        ShadowSystemClock.advanceBy(Duration.ofMillis(14_999))
        assertEquals(1L, behind.remainingMillis())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        assertEquals(0L, behind.remainingMillis())
    }

    @Test fun legacyDeltaCannotMoveOfflineClockAcrossProcessRestarts() {
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 8)
        val sample = 1_800_000_000_000L
        val file = File(app.noBackupFilesDir, "biometric-server-time-v1")
        for (offset in listOf(86_400_000_000L, -86_400_000_000L)) {
            DataOutputStream(file.outputStream()).use {
                it.writeLong(sample)
                it.writeLong(900_000L)
                it.writeInt(7)
                it.writeLong(offset)
            }
            val clock = TrustedClock({ app }, { task, _ -> task.run() }) {}
            assertEquals(sample + SystemClock.elapsedRealtime(), clock.nowMillis())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            assertEquals(clock.nowMillis(), TrustedClock({ app }) {}.nowMillis())
            clock.accept(sample + 100_000)
            assertEquals(sample + 100_000, TrustedClock({ app }) {}.nowMillis())
        }
    }

    @Test fun temporaryReadFailureRecoversOfflineWithoutRestarting() {
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val sample = 1_900_000_000_000L
        DataOutputStream(File(app.noBackupFilesDir, "biometric-server-time-v1").outputStream()).use {
            it.writeLong(sample)
            it.writeLong(SystemClock.elapsedRealtime())
            it.writeInt(7)
            it.writeLong(0)
        }
        val context = object : ContextWrapper(app) {
            var unavailable = true
            override fun getNoBackupFilesDir(): File {
                if (unavailable) throw IOException("Temporary storage failure")
                return app.noBackupFilesDir
            }
        }
        val pending = ArrayDeque<Pair<Runnable, Long>>()
        val reader = TrustedClock({ context }, { task, delay -> pending.add(task to delay) }) {}
        reader.restore()
        assertEquals(1, pending.size)
        assertNull(reader.currentTimeOrNull())
        assertEquals(System.currentTimeMillis(), reader.nowMillis())
        assertNull(reader.serverTimeMillisOrNull())
        val retry = pending.removeFirst()
        assertTrue(retry.second > 0)
        context.unavailable = false
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        retry.first.run()
        assertEquals(sample + 2_000, reader.nowMillis())
        assertTrue(pending.isEmpty())
    }

    @Test fun failedReadsNeverAuthorizeWallTimeAndDoNotPreventOnlineRecovery() {
        val app = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = throw IOException("Storage unavailable")
        }
        val pending = ArrayDeque<Runnable>()
        var monitorStarted = false
        val reader = TrustedClock({ context }, { task, _ -> pending.add(task) }) { monitorStarted = true }
        reader.initialize()
        assertTrue(monitorStarted)
        repeat(3) { pending.removeFirst().run() }
        assertNull(reader.currentTimeOrNull())
        assertEquals(System.currentTimeMillis(), reader.nowMillis())
        assertNull(reader.serverTimeMillisOrNull())
        assertTrue(pending.isEmpty())
        reader.accept(1_900_000_000_000L)
        assertEquals(1_900_000_000_000L, reader.nowMillis())
    }

    @Test fun delayedReadCannotReplaceANewerServerSample() {
        val app = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(app) {
            var unavailable = true
            override fun getNoBackupFilesDir(): File {
                if (unavailable) throw IOException("Retry later")
                return app.noBackupFilesDir
            }
        }
        val pending = ArrayDeque<Runnable>()
        val reader = TrustedClock({ context }, { task, _ -> pending.add(task) }) {}
        reader.restore()
        val retry = pending.removeFirst()
        val fresh = 1_900_000_000_000L
        reader.accept(fresh)
        context.unavailable = false
        DataOutputStream(File(app.noBackupFilesDir, "biometric-server-time-v1").outputStream()).use {
            it.writeLong(fresh - 10_000)
            it.writeLong(SystemClock.elapsedRealtime())
            it.writeInt(-1)
            it.writeLong(0)
        }
        retry.run()
        assertEquals(fresh, reader.nowMillis())
        assertEquals(1, pending.size)
    }

    @Test fun revokedProbeCannotPublishOrDelayTheNextSample() {
        val app = RuntimeEnvironment.getApplication()
        val pending = ArrayDeque<Runnable>()
        val reader = TrustedClock({ app }, { task, _ -> pending.add(task) }) {}
        reader.accept(1_900_000_000_000L) { false }
        assertTrue(pending.isEmpty())
        assertTrue(reader.needsSample())
        reader.accept(1_800_000_000_000L) { true }
        assertEquals(1_800_000_000_000L, reader.nowMillis())
        assertEquals(1, pending.size)
    }

    @Test fun missingOrTruncatedFileDoesNotScheduleReads() {
        val app = RuntimeEnvironment.getApplication()
        val pending = ArrayDeque<Runnable>()
        val directory = app.getDir("first-use", Context.MODE_PRIVATE)
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = directory
        }
        fun restore() = TrustedClock({ context }, { task, _ -> pending.add(task) }) {}.also { it.restore() }
        val first = restore()
        assertNull(first.currentTimeOrNull())
        assertEquals(System.currentTimeMillis(), first.nowMillis())
        assertNull(first.serverTimeMillisOrNull())
        File(directory, "biometric-server-time-v1").writeBytes(byteArrayOf(1))
        assertNull(restore().currentTimeOrNull())
        assertTrue(pending.isEmpty())
    }

    @Test @Config(sdk = [30])
    fun silentRenameFailureRetriesTheOriginalSample() {
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val destination = File(app.noBackupFilesDir, "biometric-server-time-v1")
        assertTrue(destination.mkdir())
        val blocker = File(destination, "keep")
        assertTrue(blocker.createNewFile())
        val pending = ArrayDeque<Runnable>()
        val writer = TrustedClock({ app }, { task, _ -> pending.add(task) }) {}
        val utc = 1_900_000_000_000L
        writer.accept(utc)
        pending.removeFirst().run()
        assertTrue(destination.isDirectory)
        assertEquals(1, pending.size)
        assertTrue(blocker.delete() && destination.delete())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        pending.removeFirst().run()
        assertTrue(pending.isEmpty())
        assertEquals(utc + 2_000, TrustedClock({ app }) {}.nowMillis())
    }

    @Test fun failedWriteRetriesOfflineAndSurvivesRestart() {
        val app = RuntimeEnvironment.getApplication()
        val parent = File.createTempFile("blocked", ".tmp", app.cacheDir)
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = parent
        }
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val pending = ArrayDeque<Pair<Runnable, Long>>()
        val writer = TrustedClock({ context }, { task, delay -> pending.add(task to delay) }) {}
        val utc = 1_900_000_000_000L
        writer.accept(utc)
        pending.removeFirst().first.run()
        assertFalse(writer.needsSample())
        val retry = pending.removeFirst()
        assertTrue(retry.second > 0)
        assertTrue(parent.delete() && parent.mkdir())
        retry.first.run()
        assertTrue(pending.isEmpty())
        assertEquals(utc, TrustedClock({ context }) {}.nowMillis())
    }

    private val clock = TrustedClock({ RuntimeEnvironment.getApplication() }) {}

    @Test fun firstReadRestoresThePersistedClockBeforeReturning() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val sample = 1_900_000_000_000L
        val file = File(context.noBackupFilesDir, "biometric-server-time-v1")
        DataOutputStream(file.outputStream()).use {
            it.writeLong(sample)
            it.writeLong(SystemClock.elapsedRealtime())
            it.writeInt(7)
            it.writeLong(0)
        }
        assertEquals(sample, clock.nowMillis())
    }

    @Test fun offlineRebootDoesNotExpireEitherTimerWhenWallTimeChanges() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 8)
        clock.restore()
        val prefs = context.getSharedPreferences("timer", Context.MODE_PRIVATE)
        val previous = TimerSession(0)
        for (shift in listOf(-3_600_000L, 3_600_000L)) {
            val start = 1_900_000_000_000L - shift
            val end = start + 300_000
            val editor = prefs.edit()
            previous.write(editor, "lock", start, 7, 900_000, 31_000)
            previous.write(editor, "end", end, 7, 900_000, 300_000)
            editor.commit()
            assertTrue(clock.timerActive(prefs, "lock", start, 31_000))
            assertTrue(clock.timerActive(prefs, "end", end, 300_000))
        }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        val end = prefs.getLong("end", 0)
        assertFalse(clock.timerActive(prefs, "end", end, 300_000))
    }

    @Test fun processRestartUsesElapsedTimeOnlyWithMatchingBootIdentity() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("timer", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val old = TimerSession(0)
        old.write(editor, "end", 100_000, 4, 10_000, 30_000)
        old.write(editor, "unknown", 100_000, -1, 10_000, 30_000)
        editor.commit()
        val restarted = TimerSession(35_000)
        val same = prefs.getString("end.timer", null)
        val unknown = prefs.getString("unknown.timer", null)
        assertTrue(restarted.active(same, 100_000, 4, 39_999, 30_000))
        assertFalse(restarted.active(same, 100_000, 4, 40_000, 30_000))
        assertTrue(restarted.active(unknown, 100_000, -1, 64_999, 30_000))
        assertFalse(restarted.active(unknown, 100_000, -1, 65_000, 30_000))
        assertTrue(restarted.active(null, 1, 4, 35_001, 30_000))
        assertFalse(restarted.active(null, 1, 4, 65_000, 30_000))
    }

    @Test fun missingBootCountStillUsesMonotonicTimeAcrossClockCorrection() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        clock.restore()
        val prefs = context.getSharedPreferences("timer", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        clock.putTimer(editor, "end", 30_000)
        editor.commit()
        val end = prefs.getLong("end", 0)
        clock.accept(2_000_000_000_000)
        assertTrue(clock.timerActive(prefs, "end", end, 30_000))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        assertFalse(clock.timerActive(prefs, "end", end, 30_000))
    }

    @Test fun firstSyncCannotEndAnActiveLockout() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
        clock.restore()
        val prefs = context.getSharedPreferences("timer", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        clock.putTimer(editor, "lock", 31_000, storeStart = true)
        clock.putTimer(editor, "end", 31_000)
        editor.commit()
        val start = prefs.getLong("lock", 0)
        val end = prefs.getLong("end", 0)
        val server = 1_900_000_000_000L
        clock.accept(server)
        assertEquals(server, clock.nowMillis())
        assertTrue(clock.timerActive(prefs, "lock", start, 31_000))
        assertTrue(clock.timerActive(prefs, "end", end, 31_000))
        assertTrue(clock.timerActive(prefs, "end", server - 1, 31_000))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31))
        assertFalse(clock.timerActive(prefs, "lock", start, 31_000))
        assertFalse(clock.timerActive(prefs, "end", end, 31_000))
    }
}
