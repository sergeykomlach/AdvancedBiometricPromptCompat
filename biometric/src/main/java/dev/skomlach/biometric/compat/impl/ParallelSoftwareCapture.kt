package dev.skomlach.biometric.compat.impl

import dev.skomlach.biometric.compat.BiometricType

/** Each prepared route is released independently, at most once. */
internal class ParallelSoftwareCapture(types: Set<BiometricType>) {
    private val started = types.toMutableSet()
    private val pending = types.toMutableSet()

    val types: Set<BiometricType>
        @Synchronized get() = started.toSet()

    @Synchronized fun add(types: List<BiometricType>): List<BiometricType> =
        types.filter { started.add(it) }.also { pending.addAll(it) }

    @Synchronized fun unclaimed(types: Set<BiometricType>): Set<BiometricType> = types - started

    @Synchronized fun complete(type: BiometricType): Boolean = pending.remove(type)
}
