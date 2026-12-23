package dev.skomlach.biometric.compat.auth

import dev.skomlach.biometric.compat.AuthenticationResult
import dev.skomlach.biometric.compat.BiometricType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class BiometricSuspendAuthenticationTest {
    @Test
    fun customFallbackSettlesCoroutineOnceEvenWithLateSuccess() = runBlocking {
        try {
            awaitAuthenticationResult({ callback ->
                callback.onCustomFallbackSelected(3)
                callback.onSucceeded(emptySet())
            }, { error("A selected fallback is terminal") })
            error("Fallback must not authorize")
        } catch (selected: CustomFallbackSelectedException) {
            assertEquals(3, selected.optionIndex)
        }
    }

    @Test
    fun cancelledCoroutineDoesNotStartOrCancelAnotherPrompt() = runBlocking {
        var starts = 0
        var cancellations = 0
        val cancelledParent = Job().apply { cancel() }
        launch(cancelledParent, start = CoroutineStart.UNDISPATCHED) {
            awaitAuthenticationResult({ starts++ }, { cancellations++ })
        }.join()

        assertEquals(0, starts)
        assertEquals(0, cancellations)
    }

    @Test
    fun cancellationDuringStartCancelsTheOwnedPrompt() = runBlocking {
        var cancellations = 0
        val parent = Job()
        val operation = launch(parent, start = CoroutineStart.UNDISPATCHED) {
            awaitAuthenticationResult({ parent.cancel() }, { cancellations++ })
        }
        operation.join()

        assertEquals(1, cancellations)
    }

    @Test
    fun cancellationAfterStartCancelsTheOwnedPrompt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cancellations = 0
        val operation = launch {
            awaitAuthenticationResult({ started.complete(Unit) }, { cancellations++ })
        }
        started.await()
        operation.cancelAndJoin()

        assertEquals(1, cancellations)
    }

    @Test
    fun synchronousSuccessReturnsThePromptResult() = runBlocking {
        val results = setOf(AuthenticationResult(BiometricType.BIOMETRIC_FINGERPRINT))
        assertEquals(results, awaitAuthenticationResult({ it.onSucceeded(results) }, {
            error("An already completed prompt must not be cancelled")
        }))
    }
}
