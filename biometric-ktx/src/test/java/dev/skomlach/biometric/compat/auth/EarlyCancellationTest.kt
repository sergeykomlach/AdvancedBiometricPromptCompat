package dev.skomlach.biometric.compat.auth

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class EarlyCancellationTest {
    internal class Screen : FragmentActivity() {
        val replies = mutableListOf<CompatAuthenticationResult>()
        val otherReplies = mutableListOf<CompatAuthenticationResult>()
        val launcher = registerForAuthenticationResult(BiometricAuthRequestData()) { replies.add(it) }
        val other = registerForCompatAuthenticationResult { otherReplies.add(it) }
        val store get() = ViewModelProvider(this)[LauncherStore::class.java]
        var duringRecreation: (() -> Unit)? = null

        init {
            // The new instance can revoke an earlier request before its first lifecycle event.
            launcher.cancel()
            launcher.cancel()
        }

        override fun onDestroy() {
            super.onDestroy()
            if (isChangingConfigurations) duringRecreation?.invoke()
        }
    }

    internal class SignInFragment : Fragment() {
        val replies = mutableListOf<CompatAuthenticationResult>()
        val launcher = registerForAuthenticationResult(BiometricAuthRequestData()) { replies.add(it) }

        init {
            launcher.cancel()
        }
    }

    @Test fun fragmentCanCancelBeforeAttachmentWithoutAffectingAFreshRequest() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val first = SignInFragment()
            owner.get().supportFragmentManager.beginTransaction().add(first, "signIn").commitNow()
            assertTrue(first.launcher.launch())
            owner.recreate()
            val next = owner.get().supportFragmentManager.findFragmentByTag("signIn") as SignInFragment
            assertNotSame(first, next)
            assertTrue(first.replies.isEmpty())
            assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), next.replies)
            assertTrue(next.launcher.launch())
            assertEquals(1, next.replies.size)
            next.launcher.cancel()
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun cancelsRetainedHandoffOnceAndAllowsTheNextLaunch() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        try {
            val first = owner.get()
            assertTrue(first.replies.isEmpty())
            assertTrue(first.launcher.launch())
            assertTrue(first.replies.isEmpty())
            owner.recreate()
            val next = owner.get()
            assertTrue(first.replies.isEmpty())
            val canceled = CompatAuthenticationResult.Canceled(emptySet())
            assertEquals(listOf(canceled), next.replies)
            assertTrue(next.launcher.launch())
            assertEquals(listOf(canceled), next.replies)
            next.launcher.cancel()
            assertEquals(listOf(canceled, canceled), next.replies)
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun lateProviderSuccessIsCanceledOnceAfterNativeRelease() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        try {
            val first = owner.get()
            lateinit var callback: BiometricPromptCompat.AuthenticationCallback
            var stops = 0
            assertTrue(first.store.obtain("registered:0").launcher.start({ callback = it }, { stops++ }))
            owner.recreate()
            val next = owner.get()
            assertEquals(1, stops)
            assertTrue(next.replies.isEmpty())
            assertFalse(next.launcher.launch())
            callback.onSucceeded(emptySet())
            callback.onCanceled(emptySet())
            assertTrue(first.replies.isEmpty())
            assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), next.replies)
            assertTrue(next.launcher.launch())
            next.launcher.cancel()
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun disposedRegistrationCannotReleaseAnAlreadyClaimedKey() {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java)
        val activity = owner.get()
        val active = CompatAuthenticationLauncher { }
        val retired = CompatAuthenticationLauncher { error("Disposed registration received a result") }
        active.bindToOwner(activity, activity, "signIn")
        retired.bindToOwner(activity, activity, "signIn")
        retired.cancel()
        retired.dispose()
        owner.setup()
        try {
            assertFalse(retired.canLaunch(activity))
            assertTrue(active.canLaunch(activity))
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun revokesOnlyItsOwnSuccessReceivedBetweenInstances() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        try {
            val first = owner.get()
            val pending = mutableListOf<BiometricPromptCompat.AuthenticationCallback>()
            for (id in 0..1) {
                assertTrue(first.store.obtain("registered:$id").launcher.start({ pending.add(it) }, {}))
            }
            first.duringRecreation = { pending.forEach { it.onSucceeded(emptySet()) } }
            owner.recreate()
            val next = owner.get()
            assertTrue(first.replies.isEmpty())
            assertTrue(first.otherReplies.isEmpty())
            assertEquals(listOf(CompatAuthenticationResult.Success(emptySet())), next.otherReplies)
            assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), next.replies)
        } finally {
            owner.pause().stop().destroy()
        }
    }
}
