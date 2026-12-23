package dev.skomlach.biometric.compat.auth

import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatAuthenticationLauncherTest {
    @Test fun cancellationWaitsForNativeReleaseBeforeReentrantLaunch() {
        lateinit var first: BiometricPromptCompat.AuthenticationCallback
        lateinit var replacement: BiometricPromptCompat.AuthenticationCallback
        lateinit var launcher: CompatAuthenticationLauncher
        var released = false
        var stops = 0
        val results = mutableListOf<CompatAuthenticationResult>()
        launcher = CompatAuthenticationLauncher(onResult = { result ->
            results += result
            if (result is CompatAuthenticationResult.Canceled) {
                assertTrue(released)
                assertTrue(launcher.start({ replacement = it }, {}))
            }
        })
        launcher.start({ first = it }, { stops++ })
        launcher.cancel()
        launcher.cancel()
        assertEquals(1, stops)
        assertTrue(results.isEmpty())
        assertFalse(launcher.start({ error("Native session still busy") }, {}))
        released = true
        first.onCanceled(emptySet())
        first.onSucceeded(emptySet())
        replacement.onCustomFallbackSelected(1)
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet()),
            CompatAuthenticationResult.CustomFallbackSelected(1)), results)
    }

    @Test fun disposedOrCompletedCallbackCannotStealReplacement() {
        val results = mutableListOf<CompatAuthenticationResult>()
        val attempts = mutableListOf<BiometricType>()
        val launcher = CompatAuthenticationLauncher(attempts::add, onResult = results::add)
        lateinit var first: BiometricPromptCompat.AuthenticationCallback
        lateinit var next: BiometricPromptCompat.AuthenticationCallback
        var cancellations = 0
        assertTrue(launcher.start({ first = it }, { cancellations++ }))
        assertFalse(launcher.start({ error("duplicate") }, {}))
        first.onAuthAttemptFailed(BiometricType.BIOMETRIC_ANY)
        assertTrue(results.isEmpty())
        first.onCustomFallbackSelected(2)
        assertTrue(launcher.start({ next = it }, { cancellations++ }))
        first.onSucceeded(emptySet())
        first.onAuthAttemptFailed(BiometricType.BIOMETRIC_ANY)
        launcher.dispose()
        launcher.dispose()
        next.onSucceeded(emptySet())
        assertFalse(launcher.start({ error("disposed") }, {}))
        assertEquals(1, cancellations)
        assertEquals(1, attempts.size)
        assertEquals(listOf(CompatAuthenticationResult.CustomFallbackSelected(2)), results)
    }

    @Test fun synchronousCancellationAndLateSuccessSettleOnce() {
        val results = mutableListOf<CompatAuthenticationResult>()
        val launcher = CompatAuthenticationLauncher(onResult = results::add)
        lateinit var callback: BiometricPromptCompat.AuthenticationCallback
        launcher.start({ callback = it }, { callback.onCanceled(emptySet()) })
        launcher.cancel()
        callback.onSucceeded(emptySet())
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), results)
    }
}
