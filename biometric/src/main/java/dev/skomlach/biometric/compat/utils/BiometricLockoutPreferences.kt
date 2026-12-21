package dev.skomlach.biometric.compat.utils

import android.annotation.SuppressLint
import android.content.SharedPreferences

internal class BiometricLockoutPreferences(private val preferences: SharedPreferences) {
    private val lock = Any()
    private val revisions = mutableMapOf<String, Any>()

    fun <T> read(block: SharedPreferences.() -> T): T = synchronized(lock) { preferences.block() }

    fun record(
        vararg keys: String,
        isActive: () -> Boolean,
        // Authentication workers must finish the disk write before handing off the result.
        durable: Boolean = true,
        afterReset: () -> String? = { null },
        write: SharedPreferences.Editor.() -> Unit
    ): Boolean =
        synchronized(lock) {
            if (!isActive()) return@synchronized false
            val editor = preferences.edit().also(write)
            val revision = Any()
            val resetId = afterReset()
            keys.forEach { key ->
                revisions[key] = revision
                if (resetId != null) {
                    editor.putString("$key.reset", resetId)
                    revisions["$key.reset"] = revision
                }
            }
            if (durable) check(editor.commit()) { "Could not persist biometric lockout" } else editor.apply()
            true
        }

    fun snapshot(resetId: String? = null): Map<String, Any?> = synchronized(lock) {
        val values = preferences.all
        values.keys.filterNot { key ->
            resetId != null && values["${key.removeSuffix(".reset")}.reset"] == resetId
        }.associateWith { revisions[it] }
    }

    // KTX edit(commit = true) discards the commit result required to confirm the reset.
    @SuppressLint("UseKtx")
    fun clear(snapshot: Map<String, Any?>, isActive: () -> Boolean = { true }) = synchronized(lock) {
        if (!isActive()) return@synchronized
        val editor = preferences.edit()
        for ((key, revision) in snapshot) {
            if (revisions[key] === revision) {
                editor.remove(key)
                revisions.remove(key)
            }
        }
        check(editor.commit()) { "Could not persist biometric lockout reset" }
    }
}
