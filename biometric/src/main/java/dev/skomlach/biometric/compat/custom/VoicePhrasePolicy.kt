package dev.skomlach.biometric.compat.custom

import androidx.annotation.RestrictTo

/** Phrase labels identify a template family. A truncated label could select a different family. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
object VoicePhrasePolicy {
    const val MAX_LENGTH = 256

    fun requestLabel(phrase: CharSequence?): String? {
        val label = phrase?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        require((label?.length ?: 0) <= MAX_LENGTH) { "Voice phrase too long" }
        return label
    }

    fun <T> matching(templates: List<T>, phrase: String?, label: (T) -> String?): List<T> {
        val requested = phrase?.trim()
        if (requested.isNullOrEmpty()) {
            // Only a fully text-independent profile may authenticate without a label.
            return if (templates.all { label(it).isNullOrBlank() }) templates else emptyList()
        }
        if (requested.length > MAX_LENGTH) return emptyList()
        return templates.filter { label(it)?.trim() == requested }
    }
}
