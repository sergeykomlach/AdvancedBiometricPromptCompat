package dev.skomlach.biometric.compat.host

import android.os.Looper
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.AuthenticationFailureReason
import org.junit.Assert.assertFalse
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
        val first = AuthenticationSession()
        first.open(owner.get(), callback) { error("late start") }
        val stale = shadowOf(owner.get()).nextStartedActivity
        first.cancel()
        val replacement = AuthenticationSession()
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

    @Test fun recreationDuringTransferPreservesLaunchButRealLossCancelsIt() {
        for (recreate in listOf(false, true)) {
            val caller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
            val request = AuthenticationSession()
            request.open(caller.get(), callback) { starts++ }
            val intent = shadowOf(caller.get()).nextStartedActivity
            if (recreate) caller.recreate() else caller.pause().stop().destroy()
            val host = Robolectric.buildActivity(CompatPromptActivity::class.java, intent).setup()
            assertEquals(if (recreate) 1 else 0, starts)
            assertEquals(!recreate, host.get().isFinishing)
            request.close()
            host.pause().stop().destroy()
            if (recreate) caller.pause().stop().destroy()
        }
    }

    @Test fun destroyingClaimedHostBeforeResumeReleasesItsReservation() {
        val first = AuthenticationSession()
        first.open(owner.get(), callback) { error("late start") }
        val host = Robolectric.buildActivity(CompatPromptActivity::class.java,
            shadowOf(owner.get()).nextStartedActivity).create()
        AuthenticationSession().open(owner.get(), callback) { error("overlapping start") }
        assertEquals(1, failures)
        host.destroy()
        val next = AuthenticationSession()
        next.open(owner.get(), callback) { starts++ }
        Robolectric.buildActivity(CompatPromptActivity::class.java,
            shadowOf(owner.get()).nextStartedActivity).setup()
        assertEquals(1, starts)
        next.close()
    }

    @Test fun missingHostTimesOutOnceAndReleasesReservation() {
        AuthenticationSession().open(owner.get(), callback) { error("late start") }
        shadowOf(Looper.getMainLooper()).idleFor(11, TimeUnit.SECONDS)
        assertEquals(1, failures)
        val next = AuthenticationSession()
        next.open(owner.get(), callback) { error("unexpected launch") }
        next.cancel()
        assertEquals(1, failures)
    }

    @Test fun privateHostInheritsSecureWindowAndRejectsAReplayedLaunch() {
        owner.get().window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val session = AuthenticationSession()
        session.open(owner.get(), callback) { starts++ }
        val intent = shadowOf(owner.get()).nextStartedActivity
        val host = Robolectric.buildActivity(CompatPromptActivity::class.java, intent).setup()
        assertTrue(host.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertEquals(1, starts)
        session.close()
        host.pause().stop().destroy()
    }

    @Test fun callerOwnedInputAndSilentPromptsKeepTheirOwnWindow() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val main = shadowOf(Looper.getMainLooper())
        try {
            for (mode in 0..2) {
                val session = AuthenticationSession()
                val canceled = mutableListOf<Set<AuthenticationResult>>()
                val result = object : BiometricPromptCompat.AuthenticationCallback() {
                    override fun onCanceled(results: Set<AuthenticationResult>) {
                        canceled += results
                        session.close()
                    }
                }
                session.launch(host.get(), result, setup = false) { activity ->
                    BiometricPromptCompat.Builder(BiometricAuthRequest.default(), activity).apply {
                        when (mode) {
                            0 -> setBehaviorTypingView(android.widget.EditText(activity))
                            1 -> setBehaviorSignatureContainer(android.widget.FrameLayout(activity))
                            else -> enableSilentAuth()
                        }
                    }
                }
                assertEquals(null, shadowOf(host.get()).nextStartedActivity)
                session.cancel()
                main.idle()
                assertFalse(canceled.isEmpty())
            }
        } finally {
            host.pause().stop().destroy()
        }
    }
}
