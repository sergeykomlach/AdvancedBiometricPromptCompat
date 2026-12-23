package dev.skomlach.biometric.compat.auth

import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.BiometricType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedPromptTest {
    private val success = setOf(AuthenticationResult(BiometricType.BIOMETRIC_FINGERPRINT))

    @Test fun closeAloneReleasesTheLauncherBeforeImmediateRetry() {
        val results = mutableListOf<CompatAuthenticationResult>()
        lateinit var first: BiometricPromptCompat.AuthenticationCallback
        lateinit var next: BiometricPromptCompat.AuthenticationCallback
        lateinit var launcher: CompatAuthenticationLauncher
        var cleanups = 0
        launcher = CompatAuthenticationLauncher { result ->
            results += result
            if (results.size == 1) {
                assertEquals(1, cleanups)
                assertTrue(launcher.start({ next = it }, {}))
            }
        }
        assertTrue(launcher.start({ first = it }, { error("Already closed") }, { cleanups++ }))
        first.onUIOpened()
        first.onUIClosed()
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet())), results)
        first.onUIClosed()
        first.onSucceeded(success)
        next.onSucceeded(success)
        next.onUIClosed()
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet()),
            CompatAuthenticationResult.Success(success)), results)
        assertEquals(1, cleanups)
    }

    @Test fun closeAfterExplicitCancellationOrFallbackSettlesOnlyOnce() {
        val results = mutableListOf<CompatAuthenticationResult>()
        val launcher = CompatAuthenticationLauncher(onResult = results::add)
        lateinit var first: BiometricPromptCompat.AuthenticationCallback
        launcher.start({ first = it }, { first.onUIClosed() })
        launcher.cancel()
        first.onCanceled(emptySet())
        assertTrue(launcher.start({
            it.onCustomFallbackSelected(2)
            it.onUIClosed()
        }, {}))
        assertEquals(listOf(CompatAuthenticationResult.Canceled(emptySet()),
            CompatAuthenticationResult.CustomFallbackSelected(2)), results)
    }

    @Test fun closeAloneSettlesTheSuspendedCallerWithoutCancelingAnotherSession() = runBlocking {
        var stops = 0
        lateinit var callback: BiometricPromptCompat.AuthenticationCallback
        try {
            withTimeout(1_000) {
                awaitAuthenticationResult({
                    callback = it
                    it.onUIOpened()
                    it.onUIClosed()
                }, { stops++ })
            }
            error("A closed window cannot grant access")
        } catch (canceled: AuthPromptCanceledException) {
            assertTrue(canceled.confirmed.isEmpty())
        }
        callback.onSucceeded(success)
        callback.onUIClosed()
        assertEquals(0, stops)
    }

    @Test fun closeDoesNotReplaceACoroutineResult() = runBlocking {
        assertEquals(success, awaitAuthenticationResult({
            it.onSucceeded(success)
            it.onUIClosed()
        }, { error("Already completed") }))
    }
}
