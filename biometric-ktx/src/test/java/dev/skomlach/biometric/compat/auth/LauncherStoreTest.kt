package dev.skomlach.biometric.compat.auth

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import dev.skomlach.biometric.compat.BiometricPromptCompat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherStoreTest {
    @Test fun rotationDeliversOnlyToTheOriginalSlotAndOnlyOnce() {
        val store = LauncherStore()
        val slot = store.obtain("one")
        val received = mutableListOf<CompatAuthenticationResult>()
        val listener = Listener(received::add, {}, { _, _ -> }, {})
        slot.attach(listener)
        slot.listener = null
        val result = CompatAuthenticationResult.CustomFallbackSelected(1)
        slot.deliver(result)
        store.obtain("two").attach(listener)
        assertTrue(received.isEmpty())
        repeat(2) { store.obtain("one").attach(listener) }
        assertEquals(listOf(result), received)
        store.release("one")
        assertNotSame(slot, store.obtain("one"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class RegistrationLifecycleTest {
    internal class Screen : FragmentActivity() {
        val replies = mutableListOf<CompatAuthenticationResult>()
        val launcher = registerForCompatAuthenticationResult { replies.add(it) }
        val slot get() = ViewModelProvider(this)[LauncherStore::class.java].obtain("registered:0")
    }

    @Test fun recreatedScreenOwnsTheSameOperationAndOldScreenCannotCancel() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        val original = owner.get()
        val slot = original.slot
        lateinit var callback: BiometricPromptCompat.AuthenticationCallback
        assertTrue(slot.launcher.start({ callback = it }, { error("stale cancellation") }))
        owner.recreate()
        val replacement = owner.get()
        assertNotSame(original, replacement)
        assertSame(slot, replacement.slot)
        original.launcher.cancel()
        assertFalse(original.launcher.canLaunch(replacement))
        assertFalse(replacement.launcher.canLaunch(replacement))
        callback.onSucceeded(emptySet())
        callback.onCanceled(emptySet())
        assertTrue(original.replies.isEmpty())
        assertEquals(listOf(CompatAuthenticationResult.Success(emptySet())), replacement.replies)
        owner.pause().stop().destroy()
    }

    @Test fun realDestructionCancelsAndNeverReplaysIntoAnotherInstance() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        val original = owner.get()
        lateinit var callback: BiometricPromptCompat.AuthenticationCallback
        var stops = 0
        original.slot.launcher.start({ callback = it }, { stops++ })
        owner.pause().stop().destroy()
        val next = Robolectric.buildActivity(Screen::class.java).setup()
        callback.onSucceeded(emptySet())
        assertEquals(1, stops)
        assertTrue(original.replies.isEmpty())
        assertTrue(next.get().replies.isEmpty())
        assertTrue(next.get().launcher.canLaunch(next.get()))
        next.pause().stop().destroy()
    }

    @Test fun pausedCallerCanRevokeUndeliveredSuccessBeforeResume() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        val screen = owner.get()
        owner.pause()
        screen.slot.deliver(CompatAuthenticationResult.Success(emptySet()))
        assertTrue(screen.replies.isEmpty())
        screen.launcher.cancel()
        owner.resume()
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), screen.replies)
        owner.pause().stop().destroy()
    }

    @Test fun disposalDropsTerminalResultHeldWhileStopped() {
        val owner = Robolectric.buildActivity(Screen::class.java).setup()
        val screen = owner.get()
        owner.pause().stop()
        screen.slot.deliver(CompatAuthenticationResult.Success(emptySet()))
        screen.launcher.dispose()
        owner.restart().start().resume()
        assertTrue(screen.replies.isEmpty())
        owner.pause().stop().destroy()
    }
}
