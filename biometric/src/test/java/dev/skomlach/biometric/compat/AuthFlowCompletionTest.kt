package dev.skomlach.biometric.compat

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
    @get:Rule val temporary = TemporaryFolder()

    @Test fun explicitCancellationBeforeEnrollmentPublicationRollsBack() {
        assertEnrollmentPublication(canceledBeforeCommit = true)
    }

    @Test fun lateCancellationKeepsAnAlreadyPublishedEnrollment() {
        assertEnrollmentPublication(canceledBeforeCommit = false)
    }

    private fun assertEnrollmentPublication(canceledBeforeCommit: Boolean) {
        val commits = SoftwareEnrollmentCommits { temporary.root }
        val transaction = commits.newTransaction()
        val session = EnrollmentRollbackSession(
            start = { _: String -> EnrollmentRollbackScope(transaction) },
            finish = { _, scope, succeeded -> scope.finish(succeeded) },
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
        var committed = false
        val completion = AuthFlowCompletion(
            post = queue::addLast, ownsFlow = { true }, cleanup = {},
            release = { true }, onClosed = { events += "closed" },
            enrollmentPublication = publication,
            afterCleanup = { complete ->
                queue.addLast {
                    committed = session.finish(succeeded = true, stillOwned = publication::claim)
                    queue.addLast(complete)
                }
            }
        )
        completion.finish { events += if (committed) "success" else "canceled" }
        queue.removeFirst().invoke()
        assertEquals(SoftwareEnrollmentCommits.Status.PENDING, commits.status(id))

        if (canceledBeforeCommit) assertTrue(completion.cancelPendingEnrollment())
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

    @Test fun stalledCredentialStatusClosesTheOwnedFlowAndDropsItsLateResult() {
        val ui = ArrayDeque<Runnable>()
        val worker = ArrayDeque<Runnable>()
        val deadlines = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        var active = true
        val completion = AuthFlowCompletion(
            post = { ui.addLast(Runnable(it)) }, ownsFlow = { active }, cleanup = {},
            release = { active = false; true }, onClosed = { events += "closed" }
        )
        readOwnedAuthStatusWithDeadline(
            worker::addLast, ui::addLast, deadlines::addLast, deadlines::remove,
            { active }, { 42L }
        ) { status ->
            assertTrue(status.exceptionOrNull() is TimeoutException)
            completion.finish { events += "timeout" }
        }
        // Android's answer can return while the deadline callback is already on Main.
        worker.removeFirst().run()
        deadlines.removeFirst().run()
        while (ui.isNotEmpty()) ui.removeFirst().run()

        assertEquals(listOf("timeout", "closed"), events)
        assertFalse(active)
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
