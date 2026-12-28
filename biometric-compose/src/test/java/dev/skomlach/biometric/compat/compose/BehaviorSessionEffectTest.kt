package dev.skomlach.biometric.compat.compose

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Test

class BehaviorSessionEffectTest {
    private val host = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("Only callbacks are needed")
    }

    @Test fun recheckOnResumeAndCloseExactlyOnceEvenIfPausedDuringStart() {
        var started = 0
        var stopped = 0
        lateinit var monitor: ForegroundMonitor
        monitor = ForegroundMonitor {
            if (++started == 1) monitor.onPause(host)
            AutoCloseable { stopped++ }
        }
        monitor.onResume(host)
        assertEquals(1, stopped)
        monitor.onResume(host)
        monitor.onResume(host)
        monitor.onPause(host)
        monitor.onResume(host)
        monitor.close()
        monitor.onDestroy(host)
        monitor.onResume(host)
        assertEquals(3, started)
        assertEquals(3, stopped)
    }
}
