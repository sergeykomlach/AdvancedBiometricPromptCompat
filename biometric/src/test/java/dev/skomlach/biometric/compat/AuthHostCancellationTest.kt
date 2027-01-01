package dev.skomlach.biometric.compat

import android.app.Application
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class AuthHostCancellationTest {
    @Test fun destructionCancelsOnlyTheOriginalRequest() {
        verifyCancellation(userFirst = false)
    }

    @Test fun explicitCancellationKeepsItsCauseWhenHostIsDestroyed() {
        verifyCancellation(userFirst = true)
    }

    @Test fun setupAlsoReportsHostLossBeforeALateCancel() {
        verifyCancellation(userFirst = false, setup = true)
    }

    private fun verifyCancellation(userFirst: Boolean, setup: Boolean = false) {
        val main = shadowOf(Looper.getMainLooper())
        val original = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val next = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val first = Recorder()
        val second = Recorder()
        val prompt = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), original.get()).build()
        val replacement = BiometricPromptCompat.Builder(BiometricAuthRequest.default(), next.get()).build()
        try {
            if (setup) prompt.setupBiometric(first, false) else prompt.authenticate(first)
            main.idle()
            assertTrue(first.results.isEmpty())
            if (userFirst) prompt.cancelAuthentication()
            original.pause().stop().destroy()
            prompt.cancelAuthentication()
            main.idle()

            val expected = if (userFirst) {
                AuthenticationFailureReason.CANCELED_BY_USER
            } else {
                AuthenticationFailureReason.CANCELED
            }
            assertEquals(listOf(setOf(expected)), first.causes())
            replacement.authenticate(second)
            prompt.cancelAuthentication()
            main.idle()
            assertTrue(second.results.isEmpty())
            replacement.cancelAuthentication()
            main.idle()
            assertEquals(listOf(setOf(AuthenticationFailureReason.CANCELED_BY_USER)), second.causes())
            assertEquals(listOf(setOf(expected)), first.causes())
        } finally {
            prompt.cancelAuthentication()
            replacement.cancelAuthentication()
            if (!original.get().isDestroyed) original.pause().stop().destroy()
            next.pause().stop().destroy()
            main.idle()
        }
    }

    private class Recorder : BiometricPromptCompat.AuthenticationCallback() {
        val results = mutableListOf<Set<AuthenticationResult>>()

        override fun onCanceled(canceled: Set<AuthenticationResult>) {
            results += canceled
        }

        override fun onFailed(canceled: Set<AuthenticationResult>) = error("Unexpected failure: $canceled")

        override fun onSucceeded(confirmed: Set<AuthenticationResult>) = error("Unexpected success")

        fun causes() = results.map { batch -> batch.map { it.reason }.toSet() }
    }
}
