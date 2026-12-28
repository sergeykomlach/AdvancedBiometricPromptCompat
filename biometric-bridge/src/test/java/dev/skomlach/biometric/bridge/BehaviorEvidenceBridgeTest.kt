package dev.skomlach.biometric.bridge

import androidx.activity.ComponentActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class BehaviorEvidenceBridgeTest {
    class Host : ComponentActivity(), BehaviorEvidenceHost {
        var next: Map<String, String>? = null
        var calls = 0
        var callback: () -> Unit = {}
        override fun takeBehaviorEvidence(continuous: Boolean): Map<String, String>? {
            calls++
            callback()
            return next.also { next = null }
        }
    }

    @Test fun onlyForegroundNativeResultsCanCrossTheBridgeOnce() {
        val owner = Robolectric.buildActivity(Host::class.java).setup()
        val host = owner.get()
        val bridge = BiometricBridge()
        fun take(options: Map<String, String> = emptyMap()): Map<String, Any> {
            val result = mutableListOf<Map<String, Any>>()
            bridge.call(host, "takeContinuousEvidence", options) { result.add(it) }
            return result.single()
        }
        val sample = mapOf("verdict" to "REJECTED", "risk" to "LOW")
        host.next = sample
        assertEquals("invalidRequest", take(mapOf("verdict" to "RECOGNIZED"))["status"])
        owner.pause()
        assertEquals("hostUnavailable", take()["status"])
        assertEquals(0, host.calls)
        owner.resume()
        assertEquals(sample + ("status" to "evidence"), take())
        assertEquals("unavailable", take()["status"])
        host.next = sample + ("text" to "private")
        assertEquals(mapOf("status" to "error"), take())
        host.next = sample
        host.callback = { owner.pause() }
        assertEquals("hostUnavailable", take()["status"])
        owner.resume()
        host.next = sample
        host.callback = bridge::detach
        assertEquals("canceled", take()["status"])
        bridge.close()
        assertEquals("detached", take()["status"])
    }
}
