package dev.skomlach.common.storage

import android.annotation.SuppressLint
import android.content.SharedPreferences

/** Unavailable or unreadable protected data is never equivalent to a missing preference. */
class ProtectedStorageUnavailableException(
    message: String = "Protected storage is unavailable",
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/** Optional maintenance must not interrupt a successful, independent authentication. */
fun runProtectedStorageMaintenance(onUnavailable: (ProtectedStorageUnavailableException) -> Unit, action: () -> Unit) {
    try {
        action()
    } catch (error: ProtectedStorageUnavailableException) {
        onUnavailable(error)
    }
}

/** Unlike KTX edit(commit = true), this returns the actual persistence result to the caller. */
@JvmSynthetic
@SuppressLint("UseKtx")
internal fun SharedPreferences.commitChanges(action: SharedPreferences.Editor.() -> Unit): Boolean {
    val editor = edit()
    editor.action()
    return editor.commit()
}

/** Enrollment must not report success until its encrypted template has been persisted. */
fun SharedPreferences.editProtected(action: SharedPreferences.Editor.() -> Unit) {
    if (!commitChanges(action)) {
        throw ProtectedStorageUnavailableException("Cannot persist protected preferences")
    }
}

/** Reading/deleting enrollment names must not unnecessarily decrypt all biometric samples. */
fun SharedPreferences.protectedKeys(): Set<String> =
    if (this is EncryptedSharedPreferences) keySet().filterNotNull().toSet() else all.keys.toSet()

@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
fun SharedPreferences.visitProtectedStrings(prefix: String, visit: (String, String?) -> Boolean) {
    if (this is EncryptedSharedPreferences) {
        visitStrings(prefix, visit)
    } else {
        val snapshot = all
        for (name in snapshot.keys.filter { it.startsWith(prefix) }.sorted()) {
            if (!visit(name, snapshot[name] as? String)) return
        }
    }
}
