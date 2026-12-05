package dev.skomlach.biometric.compat.engine.internal

internal class ServiceBindingState {
    private var needsUnbind = false
    private var bindingActive = false

    @Synchronized
    fun recordBindResult(accepted: Boolean) {
        // Android registers the dispatcher before attempting the remote bind.
        needsUnbind = true
        bindingActive = accepted
    }

    @Synchronized
    fun isBindingActive(): Boolean = bindingActive

    @Synchronized
    fun consumeUnbindRequest(): Boolean {
        if (!needsUnbind) return false
        needsUnbind = false
        bindingActive = false
        return true
    }
}
