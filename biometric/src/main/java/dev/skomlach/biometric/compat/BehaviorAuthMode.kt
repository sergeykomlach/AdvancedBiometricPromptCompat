package dev.skomlach.biometric.compat

import androidx.annotation.RestrictTo

enum class BehaviorAuthMode {
    PASSIVE,
    EXPLICIT
}

/** Caller-owned input is passive only while its binding owns the builder. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@JvmSynthetic
fun BiometricPromptCompat.Builder.acquirePassiveBehaviorCapture(): AutoCloseable {
    check(passiveBehaviorOwner == null) { "A Behavior binding already owns this builder" }
    val owner = Any()
    passiveBehaviorOwner = owner
    return AutoCloseable {
        if (passiveBehaviorOwner === owner) passiveBehaviorOwner = null
    }
}
