package dev.skomlach.biometric.app

import androidx.fragment.app.FragmentActivity
import dev.skomlach.biometric.app.utils.DemoPromptGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class DemoSettingsTest {
    @Test fun registeredPromptDropsTheOldWindowOnConfigurationChange() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val gate = DemoPromptGate()
        val ticket = requireNotNull(gate.begin(controller.get()))
        ticket.host = controller.get()
        ticket.bindPrompt { error("A display change canceled a registered prompt") }
        controller.recreate()
        assertNull(ticket.owner)
        assertNull(ticket.host)
        assertTrue(ticket.current)
        assertNull(gate.begin(controller.get()))
        assertTrue(ticket.claimResult())
        assertTrue(ticket.finish())
        controller.pause().stop().destroy()
    }

    @Test fun closeCannotStealPendingCryptoOrAReplacementPrompt() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val owner = controller.get()
        val gate = DemoPromptGate()
        try {
            val crypto = requireNotNull(gate.begin(owner))
            crypto.bindPrompt { error("Already successful") }
            assertTrue(crypto.claimResult())
            assertFalse(crypto.claimResult())
            assertNull(gate.begin(owner))
            assertTrue(crypto.finish())

            val closing = requireNotNull(gate.begin(owner))
            closing.bindPrompt { error("Already closed") }
            assertFalse(crypto.claimResult())
            assertTrue(closing.claimResult())
            assertTrue(closing.finish())
            assertFalse(closing.claimResult())
            assertFalse(gate.pending.value == true)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun delayedPreflightOwnsThePromptUntilCompletionOrDestruction() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val owner = controller.get()
        val gate = DemoPromptGate()
        val first = requireNotNull(gate.begin(owner))
        assertNull(gate.begin(owner))
        assertTrue(first.finish())
        val current = requireNotNull(gate.begin(owner))
        var cancellations = 0
        current.bindPrompt { cancellations++ }
        assertFalse(first.finish())
        assertNull(gate.begin(owner))
        controller.pause().stop().destroy()
        assertEquals(1, cancellations)
        assertFalse(current.claimResult())
        assertFalse(current.finish())
        assertFalse(gate.pending.value == true)
        assertNull(gate.begin(owner))
    }

    @Test fun dialogChangesAreVisibleWithoutResumingAndStopAtDestruction() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val prefs = demoSettings
        val seen = mutableListOf<PromptSettings>()
        controller.get().observeDemoSettings { seen.add(prefs.promptSettings()) }
        prefs.edit().putBoolean("crypto", true).putBoolean("silent", true)
            .putBoolean("allowDeviceCredentials", false).commit()
        assertEquals(PromptSettings(true, true, false), seen.last())
        val before = seen.size
        controller.pause().stop().destroy()
        prefs.edit().putBoolean("crypto", false).commit()
        assertEquals(before, seen.size)
    }
}
