package dev.skomlach.biometric.compat.engine.internal.face

import dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiFaceSdkWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HuaweiFaceSdkWorkTest {
    private val worker = mutableListOf<Runnable>()
    private val deadlines = mutableListOf<Runnable>()
    private val events = mutableListOf<String>()
    private val sdk = HuaweiFaceSdkWork(worker::add, worker::remove, deadlines::add, deadlines::remove)

    private fun start(owner: Any, name: String) = sdk.start(owner, { false }) {
        HuaweiFaceSdkWork.Operation(
            start = { events += "start $name" },
            retire = { events += "retire $name"; true },
            stop = { cancelCapture -> events += "stop $name $cancelCapture" },
            onStartTimeout = { events += "timeout $name" }
        )
    }

    @Test
    fun cancellationRetiresImmediatelyAndSerializesVendorStopWithTheNextStart() {
        val old = Any()
        start(old, "old")
        worker.removeAt(0).run()
        sdk.cancel(old)
        start(Any(), "new")
        sdk.cancel(old)

        assertEquals(listOf("start old", "retire old"), events)
        worker.removeAt(0).run()
        worker.removeAt(0).run()
        assertEquals(listOf("start old", "retire old", "stop old true", "start new"), events)
        assertTrue(deadlines.isEmpty())
    }

    @Test
    fun requestWaitingBehindBlockedTeardownTimesOutAndCannotStartLater() {
        val old = Any()
        start(old, "old")
        worker.removeAt(0).run()
        sdk.cancel(old)
        start(Any(), "waiting")
        deadlines.single().run()

        assertEquals(listOf("start old", "retire old", "retire waiting", "timeout waiting"), events)
        worker.removeAt(0).run()
        assertTrue(worker.isEmpty())
        assertTrue(deadlines.isEmpty())
    }
}
