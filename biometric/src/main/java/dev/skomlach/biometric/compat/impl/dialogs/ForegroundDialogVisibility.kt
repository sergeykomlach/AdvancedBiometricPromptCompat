package dev.skomlach.biometric.compat.impl.dialogs

import dev.skomlach.biometric.compat.impl.PendingAuthStart

/** Main-thread presentation state for a compat window that can be covered by a native prompt. */
internal class ForegroundDialogVisibility(
    post: (Runnable, Long) -> Unit,
    remove: (Runnable) -> Unit,
    private val canReveal: () -> Boolean,
    private val render: (Boolean) -> Unit
) {
    private val pendingReveal = PendingAuthStart(post, remove)
    private var focused = false
    var visible = false
        private set

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (focused == hasFocus) return
        focused = hasFocus
        if (hasFocus) {
            // Give the framework window time to take focus and terminal callbacks time to settle.
            pendingReveal.schedule(300L) {
                if (!canReveal()) {
                    focused = false
                    return@schedule
                }
                visible = true
                render(true)
            }
        } else {
            pendingReveal.cancel()
            if (visible) {
                visible = false
                render(false)
            }
        }
    }
}
