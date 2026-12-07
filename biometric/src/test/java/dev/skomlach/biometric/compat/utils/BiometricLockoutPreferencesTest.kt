package dev.skomlach.biometric.compat.utils

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BiometricLockoutPreferencesTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("lockout", Context.MODE_PRIVATE)
    private val store = BiometricLockoutPreferences(prefs)

    @Test fun resetDoesNotClearAFreshLockoutWithTheSameTimestamp() {
        prefs.edit().clear().putLong("face", 123L).putLong("fingerprint", 123L).commit()
        val beforeReset = store.snapshot()

        store.record("fingerprint", isActive = { true }) { putLong("fingerprint", 123L) }
        store.clear(beforeReset, durable = true)

        assertFalse(prefs.contains("face"))
        assertEquals(123L, prefs.getLong("fingerprint", 0L))
    }

    @Test fun revokedResetAndLateLockoutBothLeaveTheCurrentStateIntact() {
        prefs.edit().clear().putLong("face", 123L).commit()
        val beforeReset = store.snapshot()

        store.clear(beforeReset, isActive = { false }, durable = true)
        store.record("fingerprint", isActive = { false }) { putLong("fingerprint", 456L) }

        assertTrue(prefs.contains("face"))
        assertFalse(prefs.contains("fingerprint"))
    }
}
