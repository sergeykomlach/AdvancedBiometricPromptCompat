package dev.skomlach.biometric.compat.compose

import androidx.activity.compose.LocalActivity
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Scope an optional native Behavior monitor to the foreground and an opaque session key.
 * Change the key on account, field, device or consent changes. On each resume [start]
 * must recheck primary authentication, consent and focus, returning null when unavailable.
 * Forward the monitor's signals to BehaviorRiskSession.evidence in the callback. No input
 * is captured by Compose itself. Keep a primary authentication route available.
 */
@Composable
fun BehaviorSessionEffect(sessionKey: Any?, start: () -> AutoCloseable?) {
    val host = LocalActivity.current as? ComponentActivity ?: return
    if (sessionKey == null) return
    val current = rememberUpdatedState(start)
    DisposableEffect(host, sessionKey) {
        val observer = ForegroundMonitor { current.value() }
        host.lifecycle.addObserver(observer)
        onDispose {
            host.lifecycle.removeObserver(observer)
            observer.close()
        }
    }
}

internal class ForegroundMonitor(private val start: () -> AutoCloseable?) : DefaultLifecycleObserver, AutoCloseable {
    private var active: AutoCloseable? = null
    private var generation = 0L
    private var disposed = false

    override fun onResume(owner: LifecycleOwner) {
        if (disposed || active != null) return
        val attempt = ++generation
        val monitor = start() ?: return
        if (generation == attempt) active = monitor else monitor.close()
    }

    override fun onPause(owner: LifecycleOwner) = stop()
    override fun onDestroy(owner: LifecycleOwner) = close()

    private fun stop() {
        generation++
        val previous = active
        active = null
        previous?.close()
    }

    override fun close() {
        disposed = true
        stop()
    }
}
