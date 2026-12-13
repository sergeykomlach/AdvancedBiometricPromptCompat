package dev.skomlach.biometric.compat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class AuthFlowGateTest {
    @Test fun timedOutCryptoCannotLaunchAPromptOrFallbackAndAllowsRetry() {
        val workers = ArrayDeque<Runnable>()
        val main = ArrayDeque<Runnable>()
        val deadlines = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        var generation = 1
        fun prepare(owner: Int) {
            prepareAuthenticationCrypto(
                registryKey = null,
                ownsRequest = { generation == owner },
                prepare = { BiometricCryptoObject() },
                onTimeout = { events += "timeout" },
                dispatchBackground = workers::addLast, dispatchMain = main::addLast,
                scheduleDeadline = deadlines::addLast, removeDeadline = deadlines::remove
            ) { events += if (it.isSuccess) "launch $owner" else "fallback" }
        }

        prepare(1)
        workers.removeFirst().run()
        deadlines.removeFirst().run()
        assertEquals(listOf("timeout"), events)
        generation++
        prepare(2)
        workers.removeFirst().run()
        while (main.isNotEmpty()) main.removeFirst().run()
        assertEquals(listOf("timeout", "launch 2"), events)
        assertTrue(deadlines.isEmpty())
    }

    @Test fun canceledCryptoDeadlineDiscardsTheQueuedRead() {
        val workers = ArrayDeque<Runnable>()
        val deadlines = ArrayDeque<Runnable>()
        var active = true
        prepareAuthenticationCrypto(
            registryKey = null,
            ownsRequest = { active }, prepare = { error("Canceled preparation") },
            onTimeout = { fail("Canceled flow timed out") },
            dispatchBackground = workers::addLast, dispatchMain = Runnable::run,
            scheduleDeadline = deadlines::addLast, removeDeadline = deadlines::remove
        ) { fail("Late crypto result") }
        active = false
        deadlines.removeFirst().run()
        workers.removeFirst().run()
    }

    @Test
    fun cancelBeforeMainStartsTheRequestSettlesItOnceAndAllowsImmediateRetry() {
        val main = mutableListOf<() -> Unit>()
        val startup = AuthStartup(main::add)
        val events = mutableListOf<String>()

        startup.submit(onCanceled = { events += "canceled" }) { error("Retired request started") }
        startup.cancelQueued()
        startup.submit(onCanceled = { error("Retry canceled by the previous request") }) { isCanceled ->
            assertFalse(isCanceled())
            events += "started replacement"
        }

        main.forEach { it() }
        assertEquals(listOf("canceled", "started replacement"), events)
    }

    @Test
    fun cancellationDuringMainAdmissionIsVisibleAfterInstallingTheCallback() {
        val startup = AuthStartup { it() }
        startup.submit(onCanceled = { error("Request was already initializing") }) { isCanceled ->
            assertFalse(isCanceled())
            startup.cancelQueued()
            assertTrue(isCanceled())
        }
    }

    @Test
    fun verifiedDeviceCredentialCannotFinishAnOperationRequiringBiometrics() {
        assertTrue(canFinishWithDeviceCredential(false, BiometricConfirmation.ANY, BiometricTrustLevel.TRUSTED_CAPTURE))
        assertFalse(canFinishWithDeviceCredential(false, BiometricConfirmation.ALL, BiometricTrustLevel.TRUSTED_CAPTURE))
        assertFalse(canFinishWithDeviceCredential(false, BiometricConfirmation.ANY, BiometricTrustLevel.SYSTEM_BIOMETRIC))
        assertFalse(canFinishWithDeviceCredential(true, BiometricConfirmation.ANY, BiometricTrustLevel.TRUSTED_CAPTURE))
    }


    @Test
    fun explicitCredentialRequestDoesNotDependOnBiometricRouteAvailability() {
        assertTrue(canStartForcedCredentialOnly(false, true, BiometricConfirmation.ANY,
            BiometricTrustLevel.TRUSTED_CAPTURE))
    }

    @Test
    fun credentialOnlyRouteDoesNotReplaceEnrollmentOrRequiredBiometrics() {
        assertFalse(canStartForcedCredentialOnly(false, false, BiometricConfirmation.ANY,
            BiometricTrustLevel.TRUSTED_CAPTURE))
        assertFalse(canStartForcedCredentialOnly(true, true, BiometricConfirmation.ANY,
            BiometricTrustLevel.TRUSTED_CAPTURE))
        assertFalse(canStartForcedCredentialOnly(false, true, BiometricConfirmation.ALL,
            BiometricTrustLevel.TRUSTED_CAPTURE))
        assertFalse(canStartForcedCredentialOnly(false, true, BiometricConfirmation.ANY,
            BiometricTrustLevel.SYSTEM_BIOMETRIC))
    }

    @Test
    fun statusReadRunsBeforeMainDeliveryAndDropsReplacedFlow() {
        val background = mutableListOf<Runnable>()
        val main = mutableListOf<Runnable>()
        var active = true
        var reads = 0
        var delivered: Int? = null
        readOwnedAuthStatus(background::add, main::add, { active }, { ++reads }) {
            delivered = it.getOrThrow()
        }

        assertEquals(0, reads)
        assertTrue(main.isEmpty())
        background.single().run()
        assertEquals(1, reads)
        assertEquals(null, delivered)
        active = false
        main.single().run()
        assertEquals(null, delivered)
    }

    @Test
    fun statusFailureReachesTheOwningFlow() {
        val main = mutableListOf<Runnable>()
        val failure = IllegalStateException("probe failed")
        var delivered: Throwable? = null
        readOwnedAuthStatus(Runnable::run, main::add, { true }, { throw failure }) {
            delivered = it.exceptionOrNull()
        }

        main.single().run()
        assertTrue(delivered === failure)
    }

    @Test
    fun timedOutPreflightReleasesTheGateAndIgnoresQueuedResult() {
        val main = mutableListOf<Runnable>()
        val deadlines = mutableListOf<Runnable>()
        val gate = AtomicBoolean(true)
        var generation = 1L
        val outcomes = mutableListOf<Result<Int>>()
        readOwnedAuthStatusWithDeadline(Runnable::run, main::add, deadlines::add, deadlines::remove,
            { gate.get() && generation == 1L }, { 7 }) { outcome ->
            outcomes += outcome
            assertTrue(gate.finishAuthFlowIfCurrent(1L, generation))
        }

        deadlines.removeAt(0).run()
        assertTrue(outcomes.single().exceptionOrNull() is TimeoutException)
        assertTrue(gate.tryStartAuthFlow())
        generation++
        main.single().run()
        assertEquals(1, outcomes.size)
    }

    @Test
    fun statusFailureRemovesThePreflightDeadline() {
        val main = mutableListOf<Runnable>()
        val deadlines = mutableListOf<Runnable>()
        val failure = IllegalStateException("probe failed")
        val outcomes = mutableListOf<Result<Unit>>()
        readOwnedAuthStatusWithDeadline(Runnable::run, main::add, deadlines::add, deadlines::remove,
            { true }, { throw failure }) { outcomes += it }

        val deadline = deadlines.single()
        main.single().run()
        assertTrue(outcomes.single().exceptionOrNull() === failure)
        assertTrue(deadlines.isEmpty())
        deadline.run()
        assertEquals(1, outcomes.size)
    }

    @Test
    fun omittedHostUsesTheResumedActivityButAnInvalidExplicitHostDoesNotRetarget() {
        assertEquals("resumed", selectBiometricAuthHost(null, { "resumed" }) { it == "resumed" })
        assertNull(selectBiometricAuthHost("destroyed", { error("explicit host retargeted") }) { false })
        assertNull(selectBiometricAuthHost<String>(null, { null }) { true })
    }

    @Test
    fun flowReplacementDoesNotWaitForSlowRouteReadOrCacheItsResult() {
        val cache = AuthFlowRouteCache<String, String?>(serializeCalculation = false)
        val reading = CountDownLatch(1)
        val allowResult = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            cache.beginFlow(1)
            val old = workers.submit<String?> {
                cache.getOrPut("fingerprint") {
                    reading.countDown()
                    check(allowResult.await(5, TimeUnit.SECONDS))
                    "old route"
                }
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            workers.submit {
                cache.endFlow(1)
                cache.beginFlow(2)
            }.get(2, TimeUnit.SECONDS)
            allowResult.countDown()
            assertEquals("old route", old.get(5, TimeUnit.SECONDS))
            assertEquals(null, cache.getOrPut("fingerprint") { null })
            assertEquals(null, cache.getOrPut("fingerprint") { "unexpected route" })
        } finally {
            allowResult.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun tryStartAuthFlowAllowsOnlyFirstCaller() {
        val inProgress = AtomicBoolean(false)

        assertTrue(inProgress.tryStartAuthFlow())
        assertFalse(inProgress.tryStartAuthFlow())
    }

    @Test
    fun canceledAuthFlowTokenCannotContinue() {
        assertFalse(
            isAuthFlowActive(
                expectedGeneration = 7,
                currentGeneration = 7,
                inProgress = true,
                canceled = true
            )
        )
    }

    @Test
    fun replacedAuthFlowRejectsOldTokenAndAcceptsCurrentToken() {
        assertFalse(
            isAuthFlowActive(
                expectedGeneration = 7,
                currentGeneration = 8,
                inProgress = true,
                canceled = false
            )
        )
        assertTrue(
            isAuthFlowActive(
                expectedGeneration = 8,
                currentGeneration = 8,
                inProgress = true,
                canceled = false
            )
        )
    }

    @Test
    fun onlyCurrentAuthFlowCanReleaseSharedGate() {
        val inProgress = AtomicBoolean(true)

        assertFalse(
            inProgress.finishAuthFlowIfCurrent(
                expectedGeneration = 7,
                currentGeneration = 8
            )
        )
        assertTrue(inProgress.get())

        assertTrue(
            inProgress.finishAuthFlowIfCurrent(
                expectedGeneration = 8,
                currentGeneration = 8
            )
        )
        assertFalse(inProgress.get())
    }

    @Test
    fun routeCacheReusesValuesOnlyInsideCurrentFlowAndInvalidatesExplicitly() {
        val cache = AuthFlowRouteCache<String, String?>()
        var calculations = 0
        val calculate = {
            calculations++
            "route"
        }

        assertTrue(cache.getOrPut("face", calculate) === "route")
        assertTrue(cache.getOrPut("face", calculate) === "route")
        assertTrue(calculations == 2)

        cache.beginFlow(7)
        cache.getOrPut("face", calculate)
        cache.getOrPut("face", calculate)
        assertTrue(calculations == 3)

        cache.invalidate()
        cache.getOrPut("face", calculate)
        assertTrue(calculations == 4)
        cache.endFlow(7)
    }

    @Test
    fun permissionRetryReplacesOnlyItsPreparedRoute() {
        val cache = AuthFlowRouteCache<String, String?>(serializeCalculation = false)
        cache.beginFlow(7)
        cache.getOrPut("face") { "denied provider" }
        cache.getOrPut("fingerprint") { "prepared fingerprint" }

        cache.setPrepared("face", "replacement provider")

        assertEquals("replacement provider", cache.peek("face"))
        assertEquals("replacement provider", cache.getOrPut("face") { error("re-read replacement") })
        assertEquals("prepared fingerprint", cache.getOrPut("fingerprint") { error("re-read unrelated route") })

        cache.setPrepared("face", null)

        assertNull(cache.getOrPut("face") { error("re-read exhausted route") })
    }

    @Test
    fun permissionRetryFiltersPreparedAvailabilityOnlyWithinItsFlow() {
        val primary = true
        val secondary = false
        val cache = AuthFlowRouteCache<Boolean, Set<String>>(serializeCalculation = false)
        cache.setPrepared(primary, setOf("inactive route"))
        assertNull(cache.peek(primary))

        cache.beginFlow(7)
        cache.getOrPut(primary) { setOf("face", "fingerprint") }
        cache.updatePrepared(primary) { it - "face" }
        cache.updatePrepared(secondary) { error("updated an unprepared entry") }
        assertEquals(setOf("fingerprint"), cache.getOrPut(primary) { error("re-read availability") })
        assertNull(cache.peek(secondary))

        cache.invalidate()
        assertNull(cache.peek(primary))
        cache.setPrepared(primary, setOf("old route"))
        cache.endFlow(7)
        cache.beginFlow(8)

        assertNull(cache.peek(primary))
        assertEquals(setOf("face"), cache.getOrPut(primary) { setOf("face") })
    }

    @Test
    fun workerReadCannotOverwritePreparedPermissionRetryRoute() {
        val cache = AuthFlowRouteCache<String, String>(serializeCalculation = false)
        val reading = CountDownLatch(1)
        val allowResult = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            cache.beginFlow(7)
            val old = worker.submit<String> {
                cache.getOrPut("face") {
                    reading.countDown()
                    check(allowResult.await(5, TimeUnit.SECONDS))
                    "old provider"
                }
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))

            cache.setPrepared("face", "replacement provider")
            allowResult.countDown()
            old.get(5, TimeUnit.SECONDS)

            assertEquals("replacement provider", cache.getOrPut("face") { error("re-read replacement") })
        } finally {
            allowResult.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun systemEnrollChecksVolatileStateTwiceButPreparesModulesOnlyAfterSystemUi() {
        val beforeSystemUiCalls = mutableListOf<String>()
        runAuthPreflightStages(
            shouldPrepareModules = { false },
            checkPermissions = { next -> beforeSystemUiCalls += "permissions"; next() },
            prepareModulesTask = { next -> beforeSystemUiCalls += "prepare"; next() },
            checkSensor = { next -> beforeSystemUiCalls += "sensor"; next() },
            authenticate = { beforeSystemUiCalls += "system-ui" }
        )
        assertEquals(listOf("permissions", "sensor", "system-ui"), beforeSystemUiCalls)

        val afterSystemUiCalls = mutableListOf<String>()
        runAuthPreflightStages(
            shouldPrepareModules = { true },
            checkPermissions = { next -> afterSystemUiCalls += "permissions"; next() },
            prepareModulesTask = { next -> afterSystemUiCalls += "prepare"; next() },
            checkSensor = { next -> afterSystemUiCalls += "sensor"; next() },
            authenticate = { afterSystemUiCalls += "authenticate" }
        )
        assertEquals(
            listOf("permissions", "sensor", "prepare", "authenticate"),
            afterSystemUiCalls
        )
    }

    @Test
    fun terminalCallbackRunsAfterFlowIsReleased() {
        val calls = mutableListOf<String>()

        val dispatched = dispatchAfterFlowFinished(
            finishFlow = { calls += "finish"; true },
            dispatch = { calls += "callback" }
        )

        assertTrue(dispatched)
        assertEquals(listOf("finish", "callback"), calls)
    }

    @Test
    fun staleFlowDoesNotDispatchTerminalCallback() {
        var callbackCalled = false

        val dispatched = dispatchAfterFlowFinished(
            finishFlow = { false },
            dispatch = { callbackCalled = true }
        )

        assertFalse(dispatched)
        assertFalse(callbackCalled)
    }
}
