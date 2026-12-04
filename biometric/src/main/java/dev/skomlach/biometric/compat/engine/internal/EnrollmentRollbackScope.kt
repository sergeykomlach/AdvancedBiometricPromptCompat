package dev.skomlach.biometric.compat.engine.internal

import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentCommits

/** Every setup path needs an explicit, fresh tag; null is a destructive remove-all sentinel. */
internal fun <T> provisionalEnrollment(create: (String) -> T): T =
    create(java.util.UUID.randomUUID().toString())

/** Owns only templates created by one provisional enrollment, including retries. */
internal class EnrollmentRollbackScope(private val transaction: SoftwareEnrollmentCommits.Transaction? = null) {
    private data class Attempt(val id: String?, val rollback: () -> Unit)
    private var succeeded: Boolean? = null
    private val actions = ArrayList<Attempt>()
    private var confirmedId: String? = null
    private var finalizing = false

    @Synchronized
    fun nextId(): String {
        check(!finalizing && succeeded == null) { "Enrollment scope is already finishing" }
        return transaction?.newId() ?: provisionalEnrollment { it }
    }

    @Synchronized
    fun confirm(id: String) {
        if (!finalizing && succeeded == null && actions.any { it.id == id }) confirmedId = id
    }

    @Synchronized
    fun freezeApprovedId(): String? {
        finalizing = true
        return confirmedId.takeIf { transaction != null }
    }

    fun record(id: String? = null, rollback: () -> Unit) {
        val rollbackNow = synchronized(this) {
            when (succeeded) {
                null -> { actions.add(Attempt(id, rollback)); false }
                true -> transaction != null && id != confirmedId
                false -> true
            }
        }
        if (rollbackNow) rollback()
    }

    fun finish(succeeded: Boolean) {
        val pending = synchronized(this) {
            if (this.succeeded != null) return
            this.succeeded = succeeded
            actions.filter { !succeeded || (transaction != null && it.id != confirmedId) }
                .also { actions.clear() }
        }
        pending.forEach { it.rollback() }
    }
}
