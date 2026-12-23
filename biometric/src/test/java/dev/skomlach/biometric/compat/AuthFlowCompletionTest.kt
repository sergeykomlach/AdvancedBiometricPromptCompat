package dev.skomlach.biometric.compat

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentCommits
import dev.skomlach.biometric.compat.engine.internal.EnrollmentRollbackScope
import dev.skomlach.biometric.compat.engine.internal.EnrollmentRollbackSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class AuthFlowCompletionTest {
    @Test fun pinRetryRestartsBiometricNotificationsWithoutReopeningThePublicUi() {
        val events = mutableListOf<String>()
        val ui = AuthFlowUi(AtomicBoolean(false)) { events.add("dismiss") }
        fun open(credential: Boolean) {
            if (ui.openStage(notificationsEnabled = !credential) { events.add("show") }) {
                events.add("opened")
            }
        }
        open(credential = false)
        open(credential = false)
        ui.dismissNotifications()
        open(credential = true)
        open(credential = false)
        ui.dismissNotifications()
        ui.dismissNotifications()
        assertEquals(listOf("show", "opened", "dismiss", "show", "dismiss"), events)
    }

    @get:Rule val temporary = TemporaryFolder()

    @Test fun explicitCancellationBeforeEnrollmentPublicationRollsBack() {
        assertEnrollmentPublication(canceledBeforeCommit = true)
    }

    @Test fun lateCancellationKeepsAnAlreadyPublishedEnrollment() {
        assertEnrollmentPublication(canceledBeforeCommit = false)
    }

    @Test fun stoppingTheHostRevokesPublicationEvenIfItRestartsBeforeTheWrite() {
        val host = TestHost()
        assertEnrollmentPublication(canceledBeforeCommit = true) { _, publication ->
            publication.observeHost(host)
            host.lifecycle.currentState = Lifecycle.State.CREATED
            host.lifecycle.currentState = Lifecycle.State.STARTED
            assertTrue(publication.isCanceled)
        }
    }

    @Test fun aVisiblePausedHostCanStillPublishEnrollment() {
        val host = TestHost()
        assertEnrollmentPublication(canceledBeforeCommit = false) { _, publication ->
            publication.observeHost(host)
            host.lifecycle.currentState = Lifecycle.State.STARTED
            assertFalse(publication.isCanceled)
        }
    }

    private class TestHost : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
    }

    private fun assertEnrollmentPublication(
        canceledBeforeCommit: Boolean,
        interrupt: ((AuthFlowCompletion, EnrollmentPublication) -> Unit)? = null
    ) {
        val commits = SoftwareEnrollmentCommits { temporary.root }
        val transaction = commits.newTransaction()
        var committed = false
        val session = EnrollmentRollbackSession(
            start = { _: String -> EnrollmentRollbackScope(transaction) },
            finish = { _, scope, succeeded ->
                if (succeeded) assertTrue(committed)
                scope.finish(succeeded)
            },
            transaction = transaction
        )
        val scope = session.track("face")
        val id = scope.nextId()
        val templates = mutableSetOf("existing", id)
        scope.record(id) { templates.remove(id) }
        scope.confirm(id)

        val publication = EnrollmentPublication()
        val queue = ArrayDeque<() -> Unit>()
        val events = mutableListOf<String>()
        val completion = AuthFlowCompletion(
            post = queue::addLast, ownsFlow = { true }, cleanup = {},
            release = { publication.stopObserving(); true }, onClosed = { events += "closed" },
            enrollmentPublication = publication,
            afterCleanup = { complete ->
                queue.addLast {
                    session.finish(succeeded = true, stillOwned = publication::claim, onPublished = {
                        assertEquals(SoftwareEnrollmentCommits.Status.VISIBLE, commits.status(id))
                        committed = true
                    })
                    queue.addLast(complete)
                }
            }
        )
        completion.finish { events += if (committed) "success" else "canceled" }
        queue.removeFirst().invoke()
        assertEquals(SoftwareEnrollmentCommits.Status.PENDING, commits.status(id))

        interrupt?.invoke(completion, publication)
        if (interrupt == null && canceledBeforeCommit) assertTrue(completion.cancelPendingEnrollment())
        queue.removeFirst().invoke()
        if (!canceledBeforeCommit) assertFalse(completion.cancelPendingEnrollment())
        queue.removeFirst().invoke()

        if (canceledBeforeCommit) {
            assertEquals(setOf("existing"), templates)
            assertEquals(SoftwareEnrollmentCommits.Status.ABANDONED, commits.status(id))
            assertEquals(listOf("canceled", "closed"), events)
        } else {
            assertEquals(setOf("existing", id), templates)
            assertEquals(SoftwareEnrollmentCommits.Status.VISIBLE, commits.status(id))
            assertEquals(listOf("success", "closed"), events)
        }
    }

    @Test fun stalledCleanupReleasesTheSlotAndRevokesLatePublication() {
        val ui = ArrayDeque<() -> Unit>()
        val deadlines = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        val publication = EnrollmentPublication()
        val gate = AtomicBoolean(true)
        lateinit var completeWork: () -> Unit
        val completion = AuthFlowCompletion(
            post = ui::addLast,
            ownsFlow = gate::get,
            cleanup = { events += "cleanup" },
            release = { gate.compareAndSet(true, false) },
            onClosed = { events += "closed" },
            enrollmentPublication = publication,
            afterCleanup = { completeWork = it },
            scheduleCleanupDeadline = deadlines::addLast,
            removeCleanupDeadline = { deadlines.remove(it) },
            onCleanupTimeout = { events += "timeout" }
        )

        completion.finish { events += "terminal" }
        ui.removeFirst().invoke()
        deadlines.removeFirst().run()

        assertTrue(gate.tryStartAuthFlow())
        assertFalse(publication.claim())
        completeWork()

        assertEquals(listOf("cleanup", "timeout", "terminal", "closed"), events)
        assertTrue(gate.get())
    }

    @Test fun stalledCredentialStatusClosesTheOwnedFlowAndDropsItsLateResult() {
        val ui = ArrayDeque<Runnable>()
        val worker = ArrayDeque<Runnable>()
        val deadlines = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        var active = true
        var client: BiometricPromptCompat.AuthenticationCallback? = object : BiometricPromptCompat.AuthenticationCallback() {
            override fun onFailed(canceled: Set<AuthenticationResult>) {
                assertFalse(active)
                events += canceled.single().reason!!.name
            }
        }
        val completion = AuthFlowCompletion(
            post = { ui.addLast(Runnable(it)) }, ownsFlow = { active }, cleanup = {},
            release = { active = false; client = null; true }, onClosed = { events += "closed" }
        )
        readOwnedAuthStatusWithDeadline(
            worker::addLast, ui::addLast, deadlines::addLast, deadlines::remove,
            { active }, { 42L }
        ) { status ->
            assertTrue(status.exceptionOrNull() is TimeoutException)
            dispatchStatusFailure(requireNotNull(client), completion,
                setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY, reason = AuthenticationFailureReason.TIMEOUT))
            ) { error("Active prompt must release through its completion") }
        }
        // Android's answer can return while the deadline callback is already on Main.
        worker.removeFirst().run()
        deadlines.removeFirst().run()
        while (ui.isNotEmpty()) ui.removeFirst().run()

        assertEquals(listOf("TIMEOUT", "closed"), events)
        assertFalse(active)
    }

    @Test fun deviceCredentialDoesNotAcknowledgeBiometricEnrollmentChanges() {
        val confirmed = enrollmentAcknowledgements<String>(
            setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY)),
            credential = true, enrolledThisRun = null
        ) { error("PIN has no biometric source") }
        assertFalse(confirmed.systemPrompt)
        assertTrue(confirmed.modules.isEmpty())
    }

    @Test fun enrollmentAcknowledgementUsesOnlyTheWinningBackend() {
        val face = BiometricType.BIOMETRIC_FACE
        val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
        val modules = mapOf(face to "FaceTF", fingerprint to "ZKFinger")
        val source = enrollmentAcknowledgements(setOf(AuthenticationResult(face)), false, null, modules::get)
        assertFalse(source.systemPrompt)
        assertEquals(setOf("FaceTF"), source.modules)
        val native = enrollmentAcknowledgements<String>(
            setOf(AuthenticationResult(BiometricType.BIOMETRIC_ANY)), false, null
        ) { error("An untyped system success cannot identify a legacy module") }
        assertTrue(native.systemPrompt)
        assertTrue(native.modules.isEmpty())

        val results = setOf(AuthenticationResult(face), AuthenticationResult(fingerprint))
        val setup = enrollmentAcknowledgements(results, false, setOf(face), modules::get)
        assertEquals(setOf("FaceTF"), setup.modules)
        val all = enrollmentAcknowledgements(results, false, null, modules::get)
        assertEquals(setOf("FaceTF", "ZKFinger"), all.modules)
    }

    @Test fun enrollmentAttributionUsesTheCapturedFactorsEvenAfterCompletionExpandsTheSet() {
        val voice = BiometricType.BIOMETRIC_VOICE
        val finger = BiometricType.BIOMETRIC_FINGERPRINT
        val results = setOf(AuthenticationResult(voice), AuthenticationResult(finger))
        val enrolled = mutableSetOf(voice)
        val routes = mutableMapOf(voice to BiometricProviderType.SOFTWARE, finger to BiometricProviderType.HARDWARE)
        val captured = enrollmentAcknowledgements(results, false, enrolled, routes::get)
        enrolled += finger
        routes.clear()
        assertEquals(mapOf(voice to AuthenticationSource.SOFTWARE_BIOMETRIC, finger to AuthenticationSource.UNKNOWN),
            captured.completedFactors(results, false) { it }.associate { it.type to it.source })
    }

    @Test fun credentialSuccessChecksAccessibilityAfterAsynchronousCleanup() {
        val queue = mutableListOf<() -> Unit>()
        var active = true
        var settingsGeneration = 10L
        val credentialGeneration = settingsGeneration
        val events = mutableListOf<String>()
        val completion = AuthFlowCompletion(
            post = { queue += it }, ownsFlow = { active }, cleanup = {},
            release = { active = false; true }, onClosed = { events += "closed" },
            afterCleanup = { complete -> queue += complete }
        )
        completion.finish {
            events += if (isCredentialAccessibilityCurrent(credentialGeneration, settingsGeneration))
                "success" else "canceled"
        }

        queue.removeAt(0).invoke()
        assertTrue(events.isEmpty())
        settingsGeneration++
        queue.removeAt(0).invoke()
        assertEquals(listOf("canceled", "closed"), events)
    }

    @Test fun terminalCallbackCanStartNextFlowAfterCleanup() {
        val queue = mutableListOf<() -> Unit>()
        val calls = mutableListOf<String>()
        val gate = AtomicBoolean(true)
        val completion = AuthFlowCompletion(
            post = { queue += it }, ownsFlow = { gate.get() },
            cleanup = { calls += "cleanup" },
            release = { calls += "release"; gate.compareAndSet(true, false) },
            onClosed = { calls += "closed" }
        )
        completion.finish {
            calls += "success"
            assertTrue(gate.tryStartAuthFlow())
        }
        completion.finish()
        completion.finish { fail("duplicate result") }
        assertEquals(1, queue.size)
        queue.removeAt(0).invoke()
        assertEquals(listOf("cleanup", "release", "success", "closed"), calls)
        assertTrue(gate.get())
    }

    @Test fun failureBeforeUiOpenedStillReleasesFlowExactlyOnce() {
        val queue = mutableListOf<() -> Unit>()
        var released = 0
        var failed = 0
        val completion = AuthFlowCompletion({ queue += it }, { true }, {}, { released++; true }, {})
        completion.finish { failed++ }
        queue.removeAt(0).invoke()
        completion.finish { failed++ }
        assertEquals(1, released)
        assertEquals(1, failed)
        assertTrue(queue.isEmpty())
    }

    @Test fun oldFlowCannotCleanUpOrNotifyAfterReplacement() {
        val queue = mutableListOf<() -> Unit>()
        val completion = AuthFlowCompletion({ queue += it }, { false }, { fail("stale cleanup") }, { fail("stale release"); false }, { fail("stale close") })
        completion.finish { fail("stale terminal") }
        queue.single().invoke()
    }

    @Test fun closeCallbackCanStartNextFlowWithoutATerminalEvent() {
        val queue = mutableListOf<() -> Unit>()
        val gate = AtomicBoolean(true)
        val completion = AuthFlowCompletion({ queue += it }, { gate.get() }, {}, { gate.compareAndSet(true, false) }, { assertTrue(gate.tryStartAuthFlow()) })
        completion.finish()
        queue.single().invoke()
        assertTrue(gate.get())
    }
    @Test fun callbacksTriggeredByCleanupCannotOverrideTheTerminalResult() {
        val queue = mutableListOf<() -> Unit>()
        val events = mutableListOf<String>()
        lateinit var completion: AuthFlowCompletion
        completion = AuthFlowCompletion(
            post = { queue += it }, ownsFlow = { true },
            cleanup = { completion.finish { fail("cleanup cancellation replaced success") } },
            release = { true }, onClosed = { events += "closed" }
        )
        completion.finish { events += "success" }
        queue.single().invoke()
        assertEquals(listOf("success", "closed"), events)
    }

    @Test fun enrollmentRollbackKeepsGateUntilCleanupCompletes() {
        val queue = mutableListOf<() -> Unit>()
        val events = mutableListOf<String>()
        val completion = AuthFlowCompletion(
            post = { queue += it }, ownsFlow = { true },
            cleanup = { events += "ui cleanup" },
            release = { events += "released"; true },
            onClosed = { events += "closed" },
            afterCleanup = { complete -> queue += { events += "rollback"; complete() } }
        )
        completion.finish { events += "cancelled" }
        queue.removeAt(0).invoke()
        assertEquals(listOf("ui cleanup"), events)
        assertTrue(completion.isFinishing())
        queue.removeAt(0).invoke()
        assertEquals(listOf("ui cleanup", "rollback", "released", "cancelled", "closed"), events)
    }
}
