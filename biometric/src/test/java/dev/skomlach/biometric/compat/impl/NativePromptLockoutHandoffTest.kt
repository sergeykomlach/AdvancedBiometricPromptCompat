package dev.skomlach.biometric.compat.impl

import androidx.lifecycle.Lifecycle
import dev.skomlach.biometric.compat.utils.appstate.shouldDismissForHostLifecycle
import dev.skomlach.biometric.compat.utils.appstate.shouldDismissForMissingPromptFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeoutException

class NativePromptLockoutHandoffTest {
    private val background = mutableListOf<Runnable>()
    private val main = mutableListOf<Runnable>()
    private val deadlines = mutableListOf<Runnable>()
    private val outcomes = mutableListOf<Result<Unit>>()
    private var ownsAttempt = true
    private var handoffOpen = false
    private var writes = 0

    private fun start(beforeWrite: () -> Unit = {}) {
        awaitNativePromptLockout(
            keepHandoffOpen = { handoffOpen = true },
            ownsAttempt = { ownsAttempt },
            record = { canRecord ->
                beforeWrite()
                if (canRecord()) writes++
            },
            dispatchBackground = { background.add(it) },
            dispatchMain = { main.add(it) },
            scheduleDeadline = { deadlines.add(it) },
            removeDeadline = { deadlines.remove(it) },
            onSettled = { outcomes.add(it) },
        )
    }

    @Test
    fun removingTheNativeFragmentDuringLockoutKeepsTheHandoffOpen() {
        start()
        assertFalse(shouldDismissForMissingPromptFragment(0, handoffOpen))
        assertTrue(outcomes.isEmpty())
        assertEquals(0, writes)

        background.removeAt(0).run()
        main.removeAt(0).run()

        assertEquals(1, writes)
        assertTrue(outcomes.single().isSuccess)
        assertTrue(deadlines.isEmpty())
    }

    @Test
    fun deadlineSettlesOnceAndDropsAWriteThatIsStillWaiting() {
        start { deadlines.removeAt(0).run() }
        background.removeAt(0).run()
        main.forEach(Runnable::run)

        assertTrue(outcomes.single().exceptionOrNull() is TimeoutException)
        assertEquals(0, writes)
    }

    @Test
    fun stoppedHostStillCancelsAndLateWorkDoesNotReachTheNextAttempt() {
        start()
        assertTrue(shouldDismissForHostLifecycle(Lifecycle.Event.ON_STOP))
        ownsAttempt = false

        background.removeAt(0).run()
        deadlines.removeAt(0).run()

        assertTrue(outcomes.isEmpty())
        assertTrue(main.isEmpty())
        assertEquals(0, writes)
    }
}
