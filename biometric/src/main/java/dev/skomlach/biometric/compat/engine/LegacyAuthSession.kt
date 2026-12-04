package dev.skomlach.biometric.compat.engine

import dev.skomlach.biometric.compat.BiometricType

/** Ownership lasts until cancellation, even when one of several modules has completed. */
internal class LegacyAuthSession {
    private var owner: Any? = null
    // A null tag means the type already received a terminal unavailability result.
    private val modules = mutableMapOf<BiometricType, Int?>()

    @Synchronized fun isOccupied(): Boolean = owner != null
    @Synchronized fun owns(candidate: Any): Boolean = owner === candidate
    @Synchronized fun claim(candidate: Any): Boolean {
        if (owner != null && owner !== candidate) return false
        owner = candidate
        return true
    }
    @Synchronized fun add(candidate: Any, type: BiometricType, moduleTag: Int): Boolean {
        if (owner !== candidate || type in modules || moduleTag in modules.values) return false
        modules[type] = moduleTag
        return true
    }

    @Synchronized fun finishUnstarted(candidate: Any, type: BiometricType): Boolean {
        if (owner !== candidate || type in modules) return false
        modules[type] = null
        return true
    }

    @Synchronized fun clear() {
        owner = null
        modules.clear()
    }
}
