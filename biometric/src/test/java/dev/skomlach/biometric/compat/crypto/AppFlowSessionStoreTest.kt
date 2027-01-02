package dev.skomlach.biometric.compat.crypto

import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowLog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AppFlowSessionStoreTest {
    @Test fun lockedSessionDoesNotExposeKeyNamesToDiagnostics() {
        val old = BiometricLoggerImpl.DEBUG
        val marker = "private-alias-marker"
        try {
            BiometricLoggerImpl.DEBUG = true
            val manager = AppFlowCryptographyManagerInterface()
            val failure = assertThrows(IllegalStateException::class.java) {
                manager.getInitializedCipherForEncryption(marker, false)
            }
            assertFalse(failure.message.orEmpty().contains(marker))
            val entries = ShadowLog.getLogsForTag("BiometricLogging")
            assertTrue(entries.any { it.msg.contains("AppFlow encryption init failed") })
            assertFalse(entries.any { it.msg.contains(marker) || it.throwable?.message?.contains(marker) == true })
            assertNull(entries.last { it.msg.contains("AppFlow encryption init failed") }.throwable)
        } finally {
            BiometricLoggerImpl.DEBUG = old
        }
    }

    @Test fun expiresAtReadEvenWhenScheduledCleanupHasNotRun() {
        val name = "session"
        val secret = charArrayOf('a')
        AppFlowCryptoFacade.unlockWithAppSecret(name, secret)
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(15))
        assertNull(AppFlowSessionStore.consumeSecretOrNull(name))
        AppFlowCryptoFacade.unlockWithAppSecret(name, secret)
        ShadowSystemClock.advanceBy(Duration.ofMillis(14_999))
        assertArrayEquals(secret, AppFlowSessionStore.consumeSecretOrNull(name))
        assertNull(AppFlowSessionStore.consumeSecretOrNull(name))
    }
}
