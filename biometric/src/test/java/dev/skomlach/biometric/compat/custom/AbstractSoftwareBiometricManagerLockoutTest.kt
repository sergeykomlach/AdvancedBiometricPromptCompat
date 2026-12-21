package dev.skomlach.biometric.compat.custom

import android.content.SharedPreferences
import android.provider.Settings
import dev.skomlach.biometric.compat.utils.CredentialTimeShadow
import dev.skomlach.biometric.compat.utils.BiometricErrorLockoutPermanentFix
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.utils.pendingResetPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.storage.ProtectedStorageUnavailableException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [29])
class AbstractSoftwareBiometricManagerLockoutTest {
    @Test @org.robolectric.annotation.Config(sdk = [35], shadows = [CredentialTimeShadow::class])
    fun firstFailureAfterPinStartsFreshCounterBeforeCleanup() = CredentialTimeShadow.withCurrentService {
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        Settings.Global.putInt(AndroidContext.appContext.contentResolver, Settings.Global.BOOT_COUNT, 5)
        CredentialTimeShadow.lastPin = -1
        assertEquals(null, manager.fail(prefs))
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT, manager.fail(prefs))
        android.os.SystemClock.sleep(20)
        CredentialTimeShadow.lastPin = android.os.SystemClock.elapsedRealtime()
        synchronized(prefs) {
            assertEquals(null, manager.currentLockoutError(prefs, 2, 1, 30_000))
            assertEquals(null, manager.fail(prefs))
        }
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT, manager.fail(prefs))
    }

    @Test @org.robolectric.annotation.Config(sdk = [35], shadows = [CredentialTimeShadow::class])
    fun softwareResetRequiresProofAndPreservesNewerFailure() = CredentialTimeShadow.withCurrentService {
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        val resolver = AndroidContext.appContext.contentResolver
        Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 10)
        manager.forceImmediateLockout(prefs, 1, 1, 30_000)
        Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 11)
        CredentialTimeShadow.lastPin = -1
        fun status() = manager.currentLockoutError(prefs, 1, 1, 30_000)
        val permanent = AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT
        assertEquals(permanent, status())
        android.os.SystemClock.sleep(20)
        CredentialTimeShadow.lastPin = 1
        synchronized(prefs) {
            assertEquals(null, status())
            manager.forceImmediateLockout(prefs, 1, 1, 30_000)
        }
        assertEquals(permanent, status())
        android.os.SystemClock.sleep(20)
        CredentialTimeShadow.lastPin = android.os.SystemClock.elapsedRealtime()
        val cleaned = CountDownLatch(1)
        prefs.afterCommit = { cleaned.countDown() }
        assertEquals(null, status())
        assertTrue(cleaned.await(3, TimeUnit.SECONDS))
        assertEquals(0, prefs.getInt("permanent_lockout_count", 0))
    }

    private fun withUnavailablePrefs(action: (SharedPreferences) -> Unit) {
        val logging = LogCat.DEBUG
        LogCat.DEBUG = false
        try {
            val prefs = Proxy.newProxyInstance(javaClass.classLoader,
                arrayOf(SharedPreferences::class.java)) { _, _, _ ->
                throw ProtectedStorageUnavailableException()
            } as SharedPreferences
            action(prefs)
        } finally {
            LogCat.DEBUG = logging
        }
    }

    @Test
    fun protectedResetFailureDoesNotInterruptIndependentSuccess() = withUnavailablePrefs { prefs ->
        var success = false
        TestManager().resetPermanentState(prefs)
        success = true
        assertTrue(success)
    }

    @Test
    fun unavailableLockoutReturnsUnavailableInsteadOfUnlocked() = withUnavailablePrefs { prefs ->
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_HW_UNAVAILABLE,
            TestManager().currentLockoutError(prefs, 5, 3, 30_000))
    }

    @Test
    fun unavailableFailureCounterCannotBeSkipped() = withUnavailablePrefs { prefs ->
        assertThrows(ProtectedStorageUnavailableException::class.java) {
            TestManager().forceImmediateLockout(prefs, 5, 3, 30_000)
        }
    }
    @Test fun bootMaintenanceKeepsTemporaryTimerUntilMonotonicExpiry() {
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        manager.forceImmediateLockout(prefs, 5, 3, 30_000)
        manager.resetPermanentLockOutDurably({ true }, preserveTemporary = true)
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT,
            manager.currentLockoutError(prefs, 5, 3, 30_000))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
        val cleaned = CountDownLatch(1)
        prefs.afterCommit = { cleaned.countDown() }
        synchronized(prefs) {
            assertEquals(null, manager.currentLockoutError(prefs, 5, 3, 30_000))
            assertTrue("A status read must not commit on the caller", prefs.contains("lockout_end_timestamp"))
        }
        assertTrue(cleaned.await(3, TimeUnit.SECONDS))
        assertTrue(!prefs.contains("lockout_end_timestamp"))
    }

    @Test
    fun forceLockoutImmediatelyActivatesTemporaryLockout() {
        val prefs = FakeSharedPreferences()
        val manager = TestManager()

        manager.forceImmediateLockout(
            prefs = prefs,
            maxFailedAttemptsBeforeLockout = 5,
            maxTemporaryLockoutsBeforePermanent = 3,
            lockoutDurationMs = 30_000L
        )

        assertEquals(
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT,
            manager.currentLockoutError(
                prefs = prefs,
                maxFailedAttemptsBeforeLockout = 5,
                maxTemporaryLockoutsBeforePermanent = 3,
                lockoutDurationMs = 30_000L
            )
        )
    }

    @Test fun bootRetryPreservesNewSoftwarePermanentLockout() {
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        val pending = pendingResetPreferences()
        val operation = "boot:7:${java.util.UUID.randomUUID()}"
        pending.edit().putBoolean("pending_provider_reset", true)
            .putString("pending_credential_reset", operation).commit()
        try {
            manager.resetPermanentLockOutDurably({ true }, true, operation)
            manager.forceImmediateLockout(prefs, 5, 1, 30_000)
            manager.resetPermanentLockOutDurably({ true }, true, operation)
            assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
                manager.currentLockoutError(prefs, 5, 1, 30_000))
        } finally {
            pending.edit().remove("pending_provider_reset").remove("pending_credential_reset").commit()
        }
    }

    @Test fun previousBootCannotClearAnExistingSoftwarePermanentLockout() {
        val registry = SoftwareBiometricPromptRegistry
        val runtimes = registry.javaClass.getDeclaredField("cachedRuntimes").apply { isAccessible = true }
        val previous = runtimes.get(registry)
        val storage = FakeSharedPreferences()
        val manager = TestManager(storage)
        val pending = pendingResetPreferences()
        val resolver = AndroidContext.appContext.contentResolver
        val oldBoot = Settings.Global.getString(resolver, Settings.Global.BOOT_COUNT)
        try {
            runtimes.set(registry, listOf(SoftwareBiometricRuntime(555, manager, null, 0)))
            Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, 9)
            manager.forceImmediateLockout(storage, 5, 1, 30_000)
            pending.edit().putBoolean("pending_provider_reset", true)
                .putString("pending_credential_reset", "8:${java.util.UUID.randomUUID()}").commit()
            assertTrue(BiometricErrorLockoutPermanentFix.retryPendingCredentialReset())
            assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
                manager.currentLockoutError(storage, 5, 1, 30_000))
        } finally {
            runtimes.set(registry, previous)
            pending.edit().remove("pending_provider_reset").remove("pending_credential_reset").commit()
            Settings.Global.putString(resolver, Settings.Global.BOOT_COUNT, oldBoot)
        }
    }

    @Test fun uncertainBootRetryKeepsTheSoftwareLockoutRecordedAfterCredentialConfirmation() {
        val registry = SoftwareBiometricPromptRegistry
        val runtimes = registry.javaClass.getDeclaredField("cachedRuntimes").apply { isAccessible = true }
        val previous = runtimes.get(registry)
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        val pending = pendingResetPreferences()
        val resolver = AndroidContext.appContext.contentResolver
        val oldBoot = Settings.Global.getString(resolver, Settings.Global.BOOT_COUNT)
        try {
            runtimes.set(registry, listOf(SoftwareBiometricRuntime(555, manager, null, 0)))
            Settings.Global.putInt(resolver, Settings.Global.BOOT_COUNT, -1)
            pending.edit().putBoolean("pending_provider_reset", true)
                .putString("pending_credential_reset", "8:${java.util.UUID.randomUUID()}").commit()
            manager.forceImmediateLockout(prefs, 5, 1, 30_000)
            assertTrue(BiometricErrorLockoutPermanentFix.retryPendingCredentialReset())
            assertTrue(!pending.contains("pending_provider_reset"))
            assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
                manager.currentLockoutError(prefs, 5, 1, 30_000))
        } finally {
            runtimes.set(registry, previous)
            pending.edit().remove("pending_provider_reset").remove("pending_credential_reset").commit()
            Settings.Global.putString(resolver, Settings.Global.BOOT_COUNT, oldBoot)
        }
    }

    @Test fun repeatedCredentialResetCannotClearAFailureAfterConfirmation() {
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        val pending = pendingResetPreferences()
        manager.forceImmediateLockout(prefs, 5, 3, 30_000)
        pending.edit().putBoolean("pending_provider_reset", true)
            .putString("pending_credential_reset", "8:recovery").commit()
        try {
            manager.resetPermanentLockOutDurably({ true }, false, "8:recovery")
            assertEquals(null, manager.currentLockoutError(prefs, 5, 3, 30_000))
            manager.forceImmediateLockout(prefs, 5, 3, 30_000)
            manager.resetPermanentLockOutDurably({ true }, false, "8:recovery")
            assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT,
                manager.currentLockoutError(prefs, 5, 3, 30_000))
        } finally {
            pending.edit().remove("pending_provider_reset").remove("pending_credential_reset").commit()
        }
    }

    @Test fun queuedCleanupLeavesAReplacementTimerIntact() {
        val prefs = FakeSharedPreferences()
        val manager = TestManager(prefs)
        val rechecked = CountDownLatch(1)
        synchronized(prefs) {
            manager.forceImmediateLockout(prefs, 5, 3, 30_000)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
            assertEquals(null, manager.currentLockoutError(prefs, 5, 3, 30_000))
            manager.forceImmediateLockout(prefs, 5, 3, 30_000)
            prefs.afterReadLong = { rechecked.countDown() }
        }
        assertTrue(rechecked.await(3, TimeUnit.SECONDS))
        assertEquals(AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT,
            manager.currentLockoutError(prefs, 5, 3, 30_000))
    }

    @Test
    fun forceLockoutEscalatesToPermanentAfterConfiguredThreshold() {
        val prefs = FakeSharedPreferences()
        val manager = TestManager()

        repeat(2) {
            manager.forceImmediateLockout(
                prefs = prefs,
                maxFailedAttemptsBeforeLockout = 5,
                maxTemporaryLockoutsBeforePermanent = 2,
                lockoutDurationMs = 30_000L
            )
        }

        assertEquals(
            AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
            manager.currentLockoutError(
                prefs = prefs,
                maxFailedAttemptsBeforeLockout = 5,
                maxTemporaryLockoutsBeforePermanent = 2,
                lockoutDurationMs = 30_000L
            )
        )
    }

    @Test
    fun concurrentManagersDoNotLoseLockoutIncrements() {
        val prefs = FakeSharedPreferences()
        val workers = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        try {
            val attempts = List(8) {
                workers.submit {
                    val manager = TestManager()
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    repeat(8) { manager.forceImmediateLockout(prefs, 5, 64, 30_000L) }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            attempts.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(
                AbstractSoftwareBiometricManager.CUSTOM_BIOMETRIC_ERROR_LOCKOUT_PERMANENT,
                TestManager().currentLockoutError(prefs, 5, 64, 30_000L)
            )
        } finally {
            workers.shutdownNow()
        }
    }

    private class TestManager(private val storage: SharedPreferences? = null) : AbstractSoftwareBiometricManager() {
        fun resetPermanentState(prefs: SharedPreferences) = resetPermanentLockoutState(prefs)
        fun fail(prefs: SharedPreferences) = recordFailedAttemptAndGetLockout(prefs, LockoutPolicy(2, 1, 30_000))
        override fun getTimeoutMessage(): CharSequence? = null

        override fun resetLockOut() = Unit

        override fun resetPermanentLockOut() { storage?.let { resetPermanentLockoutState(it) } }

        override fun getPermissions(): List<String> = emptyList()

        override val biometricType: BiometricType = BiometricType.BIOMETRIC_ANY

        override fun isHardwareDetected(): Boolean = true

        override fun hasEnrolledBiometric(): Boolean = true

        override fun getManagers(): Set<Any> = emptySet()

        override fun remove(extra: android.os.Bundle?) = Unit

        override fun getEnrollBundle(name: String?): android.os.Bundle = android.os.Bundle()

        override fun getEnrolls(): Collection<String> = emptyList()

        override fun authenticate(
            crypto: CryptoObject?,
            flags: Int,
            cancel: android.os.CancellationSignal?,
            callback: AuthenticationCallback?,
            handler: android.os.Handler?,
            extra: android.os.Bundle?
        ) = Unit

        fun forceImmediateLockout(
            prefs: SharedPreferences,
            maxFailedAttemptsBeforeLockout: Int,
            maxTemporaryLockoutsBeforePermanent: Int,
            lockoutDurationMs: Long
        ) {
            forceLockout(
                prefs,
                LockoutPolicy(
                    maxFailedAttemptsBeforeLockout = maxFailedAttemptsBeforeLockout,
                    maxTemporaryLockoutsBeforePermanent = maxTemporaryLockoutsBeforePermanent,
                    lockoutDurationMs = lockoutDurationMs
                )
            )
        }

        fun currentLockoutError(
            prefs: SharedPreferences,
            maxFailedAttemptsBeforeLockout: Int,
            maxTemporaryLockoutsBeforePermanent: Int,
            lockoutDurationMs: Long
        ): Int? {
            return getStoredLockoutError(
                prefs,
                LockoutPolicy(
                    maxFailedAttemptsBeforeLockout = maxFailedAttemptsBeforeLockout,
                    maxTemporaryLockoutsBeforePermanent = maxTemporaryLockoutsBeforePermanent,
                    lockoutDurationMs = lockoutDurationMs
                )
            )
        }
    }

    private class FakeSharedPreferences : SharedPreferences {
        var afterCommit: () -> Unit = {}
        var afterReadLong: () -> Unit = {}
        private val data = LinkedHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? =
            data[key] as? String ?: defValue

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST")
            ((data[key] as? Set<String>)?.toMutableSet()) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Long ?: defValue).also { afterReadLong() }

        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor(data)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        private inner class Editor(
            private val target: LinkedHashMap<String, Any>
        ) : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearRequested = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = value
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?
            ): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                updates[key.orEmpty()] = null
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearRequested = true
            }

            override fun commit(): Boolean {
                apply()
                afterCommit()
                return true
            }

            override fun apply() {
                if (clearRequested) {
                    target.clear()
                }
                updates.forEach { (key, value) ->
                    if (value == null) {
                        target.remove(key)
                    } else {
                        target[key] = value
                    }
                }
            }
        }
    }
}
