package dev.skomlach.biometric.compat.custom

import android.content.SharedPreferences
import androidx.annotation.RestrictTo
import dev.skomlach.common.contextprovider.AndroidContext
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import dev.skomlach.common.storage.editProtected
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Stored templates with a staged ID are usable only after the owning setup publishes them. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
object SoftwareBiometricEnrollmentVisibility {
    internal val commits by lazy {
        SoftwareEnrollmentCommits {
            File(requireNotNull(AndroidContext.appContext.noBackupFilesDir), "biometric-enrollments")
        }
    }
    private val recovering = ConcurrentHashMap.newKeySet<String>()

    fun isVisible(id: String): Boolean = commits.status(id) == SoftwareEnrollmentCommits.Status.VISIBLE

    fun visibleIds(
        ids: Collection<String>, namespace: String, deleteAbandoned: (Set<String>) -> Unit
    ): List<String> {
        val abandoned = LinkedHashSet<String>()
        val visible = ids.filter { id ->
            when (commits.status(id)) {
                SoftwareEnrollmentCommits.Status.VISIBLE -> true
                SoftwareEnrollmentCommits.Status.ABANDONED -> { abandoned.add(id); false }
                SoftwareEnrollmentCommits.Status.PENDING -> false
            }
        }
        if (abandoned.isNotEmpty() && recovering.add(namespace)) {
            ExecutorHelper.startOnBackground {
                try {
                    deleteAbandoned(abandoned)
                } catch (error: Exception) {
                    LogCat.logException(error, "Biometric enrollment recovery")
                } finally {
                    recovering.remove(namespace)
                }
            }
        }
        return visible
    }

    fun visiblePreferenceIds(
        ids: Collection<String>, namespace: String, lock: Any, prefs: SharedPreferences,
        templatePrefix: String, identityPrefix: String? = null
    ): List<String> = visibleIds(ids, namespace) { abandoned ->
        synchronized(lock) {
            prefs.editProtected {
                abandoned.forEach { id ->
                    remove(templatePrefix + id)
                    identityPrefix?.let { remove(it + id) }
                }
            }
        }
    }
}

internal class SoftwareEnrollmentCommits(private val directory: () -> File) {
    enum class Status { VISIBLE, PENDING, ABANDONED }

    private val active = ConcurrentHashMap.newKeySet<String>()
    private val committed = object : LinkedHashMap<String, Set<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Set<String>>?): Boolean = size > 64
    }

    fun newTransaction() = Transaction(UUID.randomUUID().toString().replace("-", ""))

    fun status(id: String): Status {
        val match = STAGED_ID.matchEntire(id) ?: return Status.VISIBLE
        val transactionId = match.groupValues[1]
        if (transactionId in active) return Status.PENDING
        val cached = synchronized(committed) { committed[transactionId] }
        val approved = cached ?: try {
            val file = File(directory(), transactionId)
            if (!file.exists()) return Status.ABANDONED
            if (!file.isFile || file.length() > MAX_COMMITTED_IDS * 64L) return Status.PENDING
            val ids = file.bufferedReader(Charsets.US_ASCII).use { reader ->
                reader.lineSequence().take(MAX_COMMITTED_IDS + 1).toSet()
            }
            if (ids.isEmpty() || ids.size > MAX_COMMITTED_IDS || ids.any {
                    STAGED_ID.matchEntire(it)?.groupValues?.get(1) != transactionId
                }) return Status.PENDING
            synchronized(committed) { committed[transactionId] = ids }
            ids
        } catch (_: Exception) {
            // Unreadable metadata must never activate a template or authorize deletion.
            return Status.PENDING
        }
        return if (id in approved) Status.VISIBLE else Status.ABANDONED
    }

    internal inner class Transaction(private val transactionId: String) {
        private var attempts = 0
        private var closed = false

        @Synchronized
        fun newId(): String {
            check(!closed) { "Enrollment transaction is closed" }
            active.add(transactionId)
            return "$STAGED_PREFIX${transactionId}_${++attempts}"
        }

        fun publish(ids: Set<String>, stillOwned: () -> Boolean): Boolean {
            if (ids.isEmpty()) return stillOwned()
            check(ids.size <= MAX_COMMITTED_IDS)
            val parent = directory()
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Cannot open the enrollment commit directory")
            }
            val staging = File(parent, "$transactionId.tmp")
            try {
                staging.outputStream().use { output ->
                    output.write(ids.joinToString("\n").toByteArray(Charsets.US_ASCII))
                    output.fd.sync()
                }
                if (!stillOwned()) return false
                // Both files live in the same private directory. The rename publishes all IDs together.
                if (!staging.renameTo(File(parent, transactionId))) throw IOException("Cannot publish enrollment")
                synchronized(committed) { committed[transactionId] = ids.toSet() }
                return true
            } finally {
                staging.delete()
            }
        }

        @Synchronized
        fun close() {
            closed = true
            active.remove(transactionId)
        }
    }

    private companion object {
        const val STAGED_PREFIX = "__abpc_enroll_v1_"
        const val MAX_COMMITTED_IDS = 32
        val STAGED_ID = Regex("${STAGED_PREFIX}([0-9a-f]{32})_[0-9]{1,10}")
    }
}
