package dev.skomlach.biometric.compat.utils

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.custom.SoftwareBiometricPromptRegistry
import dev.skomlach.common.contextprovider.AndroidContext
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

// Robolectric can replace Application and its preferences while the library singleton survives.
internal fun pendingResetPreferences(): SharedPreferences =
    BiometricErrorLockoutPermanentFix::class.java.getDeclaredField("preferences").run {
        isAccessible = true
        get(BiometricErrorLockoutPermanentFix) as SharedPreferences
    }

@RunWith(RobolectricTestRunner::class)
class BiometricLockoutPreferencesTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("lockout", Context.MODE_PRIVATE)
    private val store = BiometricLockoutPreferences(prefs)
    private val pending = pendingResetPreferences()

    @Before @After fun isolateDeviceLockouts() {
        BiometricErrorLockoutPermanentFix.resetBiometricSensorPermanentlyLocked { true }
    }

    @Test fun sameBootCredentialRetryClearsOnlyLockoutsPredatingConfirmation() {
        Settings.Global.putInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT, 8)
        val face = BiometricType.BIOMETRIC_FACE
        val finger = BiometricType.BIOMETRIC_FINGERPRINT
        BiometricLockoutFix.lockout(face)
        BiometricErrorLockoutPermanentFix.setBiometricSensorPermanentlyLocked(face)
        val registry = SoftwareBiometricPromptRegistry
        registry.registeredRuntimes(AndroidContext.appContext)
        val failures = registry.javaClass.getDeclaredField("discoveryFailures").apply { isAccessible = true }
        val previous = failures.get(registry)
        try {
            failures.set(registry, listOf(IllegalStateException("Provider unavailable")))
            assertThrows(IllegalStateException::class.java) {
                BiometricErrorLockoutPermanentFix.resetBiometricSensorPermanentlyLocked()
            }
        } finally {
            failures.set(registry, previous)
        }
        assertTrue(pending.getBoolean("pending_provider_reset", false))
        assertTrue(pending.getString("pending_credential_reset", null)?.startsWith("8:") == true)
        BiometricLockoutFix.lockout(finger)
        BiometricErrorLockoutPermanentFix.setBiometricSensorPermanentlyLocked(finger)

        assertTrue(BiometricErrorLockoutPermanentFix.resetIfRebooted())
        assertFalse(BiometricLockoutFix.isLockOut(face))
        assertFalse(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(face))
        assertTrue(BiometricLockoutFix.isLockOut(finger))
        assertTrue(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(finger))
        assertFalse(pending.contains("pending_provider_reset"))
        assertFalse(pending.contains("pending_credential_reset"))
    }

    @Test fun oldBootCredentialAndLegacyPendingMarkersPreserveTemporaryLockout() {
        Settings.Global.putInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT, 9)
        for (marker in listOf("8:${java.util.UUID.randomUUID()}", "9:invalid", null)) {
            BiometricLockoutFix.lockout(BiometricType.BIOMETRIC_FACE)
            pending.edit().putBoolean("pending_provider_reset", true)
                .putString("pending_credential_reset", marker).commit()
            assertTrue(BiometricErrorLockoutPermanentFix.resetIfRebooted())
            assertTrue(BiometricLockoutFix.isLockOut(BiometricType.BIOMETRIC_FACE))
            assertFalse(pending.contains("pending_credential_reset"))
        }
    }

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
