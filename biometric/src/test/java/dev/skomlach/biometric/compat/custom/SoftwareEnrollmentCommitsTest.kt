package dev.skomlach.biometric.compat.custom

import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentCommits.Status
import dev.skomlach.biometric.compat.engine.internal.EnrollmentRollbackScope
import dev.skomlach.biometric.compat.engine.internal.EnrollmentRollbackSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SoftwareEnrollmentCommitsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun crashBeforeApprovalLeavesStagedTemplatesUnavailableAndRecoverable() {
        val directory = temporary.newFolder()
        val process = SoftwareEnrollmentCommits { directory }
        val first = process.newTransaction().newId()
        assertEquals(Status.PENDING, process.status(first))

        val restarted = SoftwareEnrollmentCommits { directory }
        assertEquals(Status.ABANDONED, restarted.status(first))
        assertEquals(Status.VISIBLE, restarted.status("previous-enrollment"))
    }

    @Test
    fun successfulSetupPublishesTwoProvidersTogetherAndDiscardsSupersededAttempts() {
        val directory = temporary.newFolder()
        val process = SoftwareEnrollmentCommits { directory }
        val transaction = process.newTransaction()
        val removed = mutableListOf<String>()
        val session = EnrollmentRollbackSession<String>(
            start = { EnrollmentRollbackScope(transaction) },
            finish = { _, scope, success -> scope.finish(success) },
            transaction = transaction
        )
        val first = session.track("fingerprint")
        val rejected = first.nextId().also { id -> first.record(id) { removed += id } }
        val fingerprint = first.nextId().also { id -> first.record(id) {}; first.confirm(id) }
        val second = session.track("face")
        val face = second.nextId().also { id -> second.record(id) {}; second.confirm(id) }

        assertEquals(Status.PENDING, process.status(fingerprint))
        assertEquals(Status.PENDING, process.status(face))
        assertTrue(session.finish(true))
        assertEquals(listOf(rejected), removed)

        val restarted = SoftwareEnrollmentCommits { directory }
        assertEquals(Status.VISIBLE, restarted.status(fingerprint))
        assertEquals(Status.VISIBLE, restarted.status(face))
        assertEquals(Status.ABANDONED, restarted.status(rejected))
    }

    @Test
    fun revokedOwnerCannotPublishApprovedTemplates() {
        val directory = temporary.newFolder()
        val process = SoftwareEnrollmentCommits { directory }
        val transaction = process.newTransaction()
        val id = transaction.newId()
        assertFalse(transaction.publish(setOf(id)) { false })
        transaction.close()
        assertEquals(Status.ABANDONED, SoftwareEnrollmentCommits { directory }.status(id))
    }
}
