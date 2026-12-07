package dev.skomlach.biometric.compat.engine.internal

import dev.skomlach.biometric.compat.custom.SoftwareEnrollmentCommits

/** Tracks started providers, not delivered success callbacks, for one whole setup flow. */
internal class EnrollmentRollbackSession<K>(
    private val start: (K) -> EnrollmentRollbackScope,
    private val finish: (K, EnrollmentRollbackScope, Boolean) -> Unit,
    private val transaction: SoftwareEnrollmentCommits.Transaction? = null
) {
    private val scopes = LinkedHashMap<K, EnrollmentRollbackScope>()
    private var finished = false

    @Synchronized
    fun hasTrackedProviders(): Boolean = scopes.isNotEmpty()

    @Synchronized
    fun track(owner: K): EnrollmentRollbackScope {
        check(!finished) { "Enrollment session is already finished" }
        return scopes.getOrPut(owner) { start(owner) }
    }

    fun finish(
        succeeded: Boolean,
        stillOwned: () -> Boolean = { true },
        onPublished: () -> Unit = {}
    ): Boolean {
        val pending = synchronized(this) {
            if (finished) return false
            finished = true
            scopes.toMap().also { scopes.clear() }
        }
        var accepted = false
        try {
            accepted = succeeded && (transaction?.publish(
                pending.values.mapNotNullTo(LinkedHashSet()) { it.freezeApprovedId() }, stillOwned
            ) ?: stillOwned())
            if (accepted) {
                transaction?.close()
                onPublished()
            }
            return accepted
        } finally {
            try {
                pending.forEach { (owner, scope) -> finish(owner, scope, accepted) }
            } finally {
                if (!accepted) transaction?.close()
            }
        }
    }
}
