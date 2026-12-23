package dev.skomlach.biometric.compat.compose

import dev.skomlach.biometric.compat.auth.CompatAuthenticationResult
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
