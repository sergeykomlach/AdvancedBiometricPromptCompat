package dev.skomlach.biometric.compat.engine.internal.behavior

enum class BehaviorMode {
    TYPING,
    SIGNATURE,
    COMBINED
}

/** Supplemental evidence only. No verdict grants access or extends an authenticated session. */
enum class BehaviorVerdict {
    RECOGNIZED, INSUFFICIENT_DATA, REJECTED
}
