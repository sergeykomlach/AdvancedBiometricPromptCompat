package dev.skomlach.biometric.compat.auth

import android.os.Looper
import androidx.activity.ComponentActivity
import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class CompatPromptHandoffTest {
    private val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private var failures = 0
    private var starts = 0
    private val callback = object : BiometricPromptCompat.AuthenticationCallback() {
        override fun onFailed(canceled: Set<AuthenticationResult>) {
            failures++
        }
    }

    @Test fun canceledIntentCannotClaimReplacementAndReplayCannotRestart() {
        val first = CompatPromptHandoff()
        first.open(owner.get(), callback) { error("late start") }
        val stale = shadowOf(owner.get()).nextStartedActivity
        first.cancel()
        val replacement = CompatPromptHandoff()
        replacement.open(owner.get(), callback) { starts++ }
        val intent = shadowOf(owner.get()).nextStartedActivity
        val old = Robolectric.buildActivity(CompatPromptActivity::class.java, stale).setup()
        assertTrue(old.get().isFinishing)
        val current = Robolectric.buildActivity(CompatPromptActivity::class.java, intent).setup()
        val replay = Robolectric.buildActivity(CompatPromptActivity::class.java, intent).setup()
        assertTrue(replay.get().isFinishing)
        assertEquals(1, starts)
        replacement.close()
        assertTrue(current.get().isFinishing)
        assertEquals(0, failures)
    }

    @Test fun missingHostTimesOutOnceAndReleasesReservation() {
        CompatPromptHandoff().open(owner.get(), callback) { error("late start") }
        shadowOf(Looper.getMainLooper()).idleFor(11, TimeUnit.SECONDS)
        assertEquals(1, failures)
        val next = CompatPromptHandoff()
        next.open(owner.get(), callback) { error("unexpected launch") }
        next.cancel()
        assertEquals(1, failures)
    }
}
