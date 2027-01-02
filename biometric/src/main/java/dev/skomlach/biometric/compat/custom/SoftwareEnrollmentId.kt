package dev.skomlach.biometric.compat.custom

import android.os.Bundle
import androidx.annotation.RestrictTo
import java.util.UUID

/**
 * Use [id] for enrollment and removal. The host owns [displayName] and the account mapping.
 * Do not pass display text or account identifiers as storage keys.
 */
class SoftwareEnrollmentId private constructor(val id: String, val displayName: String?) {
    companion object {
        private val allowed = Regex("[A-Za-z0-9_.-]+")

        @JvmStatic
        fun create(displayName: String? = null) = SoftwareEnrollmentId(UUID.randomUUID().toString(), displayName)

        /** Validate an existing provider ID without trimming, substituting or truncating. */
        @JvmStatic
        fun exact(id: String, maxLength: Int = 80): String {
            require(valid(id, maxLength)) { "Expected an exact enrollment ID" }
            return id
        }

        @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
        fun valid(id: String?, maxLength: Int = 80): Boolean =
            id != null && id.length in 1..minOf(80, maxLength) && allowed.matches(id)

        /** Keep canonical IDs stable. A legacy display name always starts a distinct profile. */
        @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
        fun forEnrollment(name: String?, maxLength: Int = 80): String =
            name?.takeIf { valid(it, maxLength) } ?: create().id

        @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
        fun removal(id: String, maxLength: Int = 80) = Bundle().apply {
            putString("enrollment_tag", exact(id, maxLength))
        }
    }
}
