package dev.skomlach.biometric.bridge

import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ReattachDeadlineTest {
    @Test fun reattachingWithoutAResultDoesNotRenewTheSameRequest() {
        val pending = PendingCall()
        val owner = Any()
        val results = mutableListOf<Any>()
        val ticket = checkNotNull(pending.begin { results += it.getValue("status") })
        ticket.bind(owner)
        var stops = 0
        ticket.stop = { stops++ }
        pending.suspendDelivery()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        pending.resumeDelivery(owner)
        pending.suspendDelivery()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        pending.resumeDelivery(owner)
        ticket.finish(mapOf("status" to "success"))
        assertEquals(listOf("canceled"), results)
        assertEquals(1, stops)
    }

    @Test fun delayedTimerAndDuplicateDetachCannotExtendAnOwnersWindow() {
        val pending = PendingCall()
        val owner = Any()
        val results = mutableListOf<Any>()
        fun begin() = checkNotNull(pending.begin { results += it.getValue("status") }).also {
            it.bind(owner)
            pending.suspendDelivery()
            it.finish(mapOf("status" to "success"))
        }
        val expired = begin()
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(59))
        pending.suspendDelivery()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        pending.resumeDelivery(owner)
        begin()
        expired.abort()
        ShadowSystemClock.advanceBy(Duration.ofMillis(59_999))
        pending.resumeDelivery(owner)
        assertEquals(listOf("canceled", "success"), results)
    }
}
