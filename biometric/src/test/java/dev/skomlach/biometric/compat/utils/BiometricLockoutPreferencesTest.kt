package dev.skomlach.biometric.compat.utils

import android.content.Context
import android.content.SharedPreferences
import android.hardware.biometrics.BiometricManager
import android.os.SystemClock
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(BiometricManager::class, minSdk = 35)
class CredentialTimeShadow {
    companion object {
        var lastPin = -1L

        fun withCurrentService(test: () -> Unit) {
            // AndroidContext can outlive Robolectric's per-test service and its shadow.
            val cached = requireNotNull(AndroidContext.appInstance)
            val current = RuntimeEnvironment.getApplication()
            val name = Context.BIOMETRIC_SERVICE
            val previous = cached.getSystemService(name)
            if (cached !== current) shadowOf(cached).setSystemService(name, current.getSystemService(name))
            try {
                test()
            } finally {
                lastPin = -1L
                if (cached !== current) shadowOf(cached).setSystemService(name, previous)
            }
        }
    }

    @Implementation(minSdk = 35)
    fun getLastAuthenticationTime(authenticators: Int): Long {
        check(authenticators == BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        if (lastPin == Long.MIN_VALUE) throw SecurityException()
        return lastPin
    }
}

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

    @Test @Config(sdk = [35], shadows = [CredentialTimeShadow::class])
    fun missingEvidenceCannotAuthorizeReset() = CredentialTimeShadow.withCurrentService {
        val resolver = AndroidContext.appContext.contentResolver
        val fix = BiometricErrorLockoutPermanentFix
        Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 8)
        CredentialTimeShadow.lastPin = Long.MIN_VALUE
        assertFalse(fix.hasNewerCredential("7:123"))
        CredentialTimeShadow.lastPin = Long.MAX_VALUE
        assertFalse(fix.hasNewerCredential("7:123"))
        CredentialTimeShadow.lastPin = 1
        for (stamp in listOf(null, "", "7", "7:-1", "7:1:2", "9:0")) {
            assertFalse(fix.hasNewerCredential(stamp))
        }
        Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, -1)
        assertFalse(fix.hasNewerCredential("7:123"))
    }

    @Test @Config(sdk = [35], shadows = [CredentialTimeShadow::class])
    fun onlyNewerDeviceCredentialClearsItsOwnGenerationOfLockout() = CredentialTimeShadow.withCurrentService {
        val resolver = AndroidContext.appContext.contentResolver
        Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 10)
        val fix = BiometricErrorLockoutPermanentFix
        val face = BiometricType.BIOMETRIC_FACE
        val finger = BiometricType.BIOMETRIC_FINGERPRINT
        fix.setBiometricSensorPermanentlyLocked(face)
        CredentialTimeShadow.lastPin = SystemClock.elapsedRealtime()
        assertTrue(fix.isBiometricSensorPermanentlyLocked(face))
        SystemClock.sleep(20)
        CredentialTimeShadow.lastPin = SystemClock.elapsedRealtime()
        fix.setBiometricSensorPermanentlyLocked(finger)
        assertFalse(fix.isBiometricSensorPermanentlyLocked(face))
        assertTrue(fix.isBiometricSensorPermanentlyLocked(finger))
        Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 11)
        CredentialTimeShadow.lastPin = -1
        assertTrue(fix.isBiometricSensorPermanentlyLocked(finger))
        CredentialTimeShadow.lastPin = 1
        assertFalse(fix.isBiometricSensorPermanentlyLocked(finger))
    }

    @Before @After fun isolateDeviceLockouts() {
        BiometricErrorLockoutPermanentFix.resetBiometricSensorPermanentlyLocked { true }
    }

    private fun withCommitResult(success: Boolean, onCommit: () -> Unit = {}): BiometricLockoutPreferences =
        BiometricLockoutPreferences(object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                val editor = prefs.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun apply() = error("Lockout returned without confirming persistence")
                    override fun commit(): Boolean {
                        onCommit()
                        return success && editor.commit()
                    }
                }
            }
        })

    @Test fun newLockoutCommitsBothKeysAndResetOwnershipBeforeReturning() {
        val storage = withCommitResult(true)
        assertTrue(storage.record("face", "face.timer", isActive = { true }, afterReset = { "operation" }) {
            putLong("face", 123L)
            putString("face.timer", "deadline")
        })
        assertEquals(123L, prefs.getLong("face", 0L))
        assertEquals("deadline", prefs.getString("face.timer", null))
        assertEquals("operation", prefs.getString("face.reset", null))
        assertEquals("operation", prefs.getString("face.timer.reset", null))
    }

    @Test fun failedCommitCannotReportSuccessfulLockoutRecording() {
        val failure = assertThrows(IllegalStateException::class.java) {
            withCommitResult(false).record("finger", "finger-uptime", isActive = { true }) {
                putBoolean("finger", false)
                putLong("finger-uptime", 123L)
            }
        }
        assertEquals("Could not persist biometric lockout", failure.message)
    }

    @Test fun resetCommitsLockoutAndOwnershipRemovalTogether() {
        var commits = 0
        val storage = withCommitResult(true) { commits++ }
        storage.record("face", "face.timer", isActive = { true }, afterReset = { "prior" }) {
            putLong("face", 123L)
            putString("face.timer", "deadline")
        }
        val snapshot = storage.snapshot()
        val keys = listOf("face", "face.timer", "face.reset", "face.timer.reset")
        assertTrue(snapshot.keys.containsAll(keys))
        commits = 0
        storage.clear(snapshot)
        assertEquals(1, commits)
        for (key in keys) {
            assertFalse(key, prefs.contains(key))
        }
    }

    @Test fun explicitResetMustConfirmPersistenceBeforeReturning() {
        assertTrue(prefs.edit().putLong("face", 123L).commit())
        val storage = withCommitResult(false)
        val failure = assertThrows(IllegalStateException::class.java) {
            storage.clear(storage.snapshot())
        }
        assertEquals("Could not persist biometric lockout reset", failure.message)
    }

    @Test fun uptimeRollbackDoesNotAuthorizePermanentReset() {
        val fix = BiometricErrorLockoutPermanentFix
        val face = BiometricType.BIOMETRIC_FACE
        fix.setBiometricSensorPermanentlyLocked(face)
        pending.edit().putLong("user_unlock_device-" + face.name + "-uptime", Long.MAX_VALUE).commit()
        assertTrue(fix.isRebootDetected())
        assertFalse(fix.retryPendingCredentialReset())
        assertTrue(fix.isBiometricSensorPermanentlyLocked(face))
        assertFalse(pending.contains("pending_provider_reset"))
        fix.resetBiometricSensorPermanentlyLocked()
        assertFalse(fix.isBiometricSensorPermanentlyLocked(face))
    }

    @Test fun credentialRetryKeepsPermanentFailuresRecordedDuringPartialMaintenance() {
        Settings.Global.putInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT, 11)
        val old = BiometricType.BIOMETRIC_FACE
        val recent = BiometricType.BIOMETRIC_FINGERPRINT
        val fix = BiometricErrorLockoutPermanentFix
        fix.setBiometricSensorPermanentlyLocked(old)
        val registry = SoftwareBiometricPromptRegistry
        registry.registeredRuntimes(AndroidContext.appContext)
        val failures = registry.javaClass.getDeclaredField("discoveryFailures").apply { isAccessible = true }
        val previous = failures.get(registry)
        try {
            failures.set(registry, listOf(IllegalStateException("Provider unavailable")))
            assertThrows(IllegalStateException::class.java) { fix.resetBiometricSensorPermanentlyLocked() }
            fix.setBiometricSensorPermanentlyLocked(recent)
            assertThrows(IllegalStateException::class.java) { fix.retryPendingCredentialReset() }
        } finally {
            failures.set(registry, previous)
        }
        assertTrue(fix.retryPendingCredentialReset())
        assertFalse(fix.isBiometricSensorPermanentlyLocked(old))
        assertTrue(fix.isBiometricSensorPermanentlyLocked(recent))
        assertFalse(pending.contains("pending_provider_reset"))
        assertFalse(fix.retryPendingCredentialReset())
    }

    @Test fun anotherBootRetiresStaleOperationsWithoutClearingPermanentFailures() {
        SoftwareBiometricPromptRegistry.registeredRuntimes(AndroidContext.appContext)
        Settings.Global.putInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT, 12)
        val fix = BiometricErrorLockoutPermanentFix
        val face = BiometricType.BIOMETRIC_FACE
        for (owner in listOf("boot:11", "11", "boot:12", "invalid")) {
            fix.setBiometricSensorPermanentlyLocked(face)
            pending.edit().putBoolean("pending_provider_reset", true)
                .putString("pending_credential_reset", "$owner:${java.util.UUID.randomUUID()}").commit()
            assertTrue(fix.retryPendingCredentialReset())
            assertTrue(fix.isBiometricSensorPermanentlyLocked(face))
            assertFalse(pending.contains("pending_provider_reset"))
            assertFalse(pending.contains("pending_credential_reset"))
        }
    }

    @Test fun uncertainBootKeepsNewPermanentFailuresOnCredentialRetry() {
        SoftwareBiometricPromptRegistry.registeredRuntimes(AndroidContext.appContext)
        val resolver = AndroidContext.appContext.contentResolver
        val fix = BiometricErrorLockoutPermanentFix
        val face = BiometricType.BIOMETRIC_FACE
        val finger = BiometricType.BIOMETRIC_FINGERPRINT
        // Either the boot counter disappeared or the credential came from another process
        // that could not read it. Neither observation establishes a new boot.
        for ((owner, boot) in listOf("8" to -1, java.util.UUID.randomUUID().toString() to 8,
            java.util.UUID.randomUUID().toString() to -1)) {
            Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, boot)
            fix.setBiometricSensorPermanentlyLocked(face)
            BiometricLockoutFix.lockout(face)
            pending.edit().putBoolean("pending_provider_reset", true)
                .putString("pending_credential_reset", "$owner:${java.util.UUID.randomUUID()}").commit()
            fix.setBiometricSensorPermanentlyLocked(finger)

            assertTrue(fix.retryPendingCredentialReset())
            assertTrue(BiometricLockoutFix.isLockOut(face))
            assertFalse(fix.isBiometricSensorPermanentlyLocked(face))
            assertTrue(fix.isBiometricSensorPermanentlyLocked(finger))
            assertFalse(pending.contains("pending_provider_reset"))
            fix.resetBiometricSensorPermanentlyLocked { true }
        }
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

        assertTrue(BiometricErrorLockoutPermanentFix.retryPendingCredentialReset())
        assertFalse(BiometricLockoutFix.isLockOut(face))
        assertFalse(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(face))
        assertTrue(BiometricLockoutFix.isLockOut(finger))
        assertTrue(BiometricErrorLockoutPermanentFix.isBiometricSensorPermanentlyLocked(finger))
        assertFalse(pending.contains("pending_provider_reset"))
        assertFalse(pending.contains("pending_credential_reset"))
    }

    @Test fun oldBootCredentialAndLegacyPendingMarkersPreserveTemporaryLockout() {
        SoftwareBiometricPromptRegistry.registeredRuntimes(AndroidContext.appContext)
        Settings.Global.putInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT, 9)
        val operation = java.util.UUID.randomUUID()
        for (marker in listOf("8:$operation", "09:$operation", "+9:$operation", "9:invalid", null)) {
            BiometricLockoutFix.lockout(BiometricType.BIOMETRIC_FACE)
            pending.edit().putBoolean("pending_provider_reset", true)
                .putString("pending_credential_reset", marker).commit()
            assertTrue(BiometricErrorLockoutPermanentFix.retryPendingCredentialReset())
            assertTrue(BiometricLockoutFix.isLockOut(BiometricType.BIOMETRIC_FACE))
            assertFalse(pending.contains("pending_credential_reset"))
        }
    }

    @Test fun resetDoesNotClearAFreshLockoutWithTheSameTimestamp() {
        prefs.edit().clear().putLong("face", 123L).putLong("fingerprint", 123L).commit()
        val beforeReset = store.snapshot()

        store.record("fingerprint", isActive = { true }) { putLong("fingerprint", 123L) }
        store.clear(beforeReset)

        assertFalse(prefs.contains("face"))
        assertEquals(123L, prefs.getLong("fingerprint", 0L))
    }

    @Test fun revokedResetAndLateLockoutBothLeaveTheCurrentStateIntact() {
        prefs.edit().clear().putLong("face", 123L).commit()
        val beforeReset = store.snapshot()

        store.clear(beforeReset, isActive = { false })
        store.record("fingerprint", isActive = { false }) { putLong("fingerprint", 456L) }

        assertTrue(prefs.contains("face"))
        assertFalse(prefs.contains("fingerprint"))
    }
}
