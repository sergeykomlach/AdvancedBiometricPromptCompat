package dev.skomlach.biometric.compat.impl.dialogs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundDialogVisibilityTest {
    private val scheduled = mutableListOf<Runnable>()
    private val renders = mutableListOf<Boolean>()
    private var windowCanReveal = true
    private val visibility = ForegroundDialogVisibility(
        { task, _ -> scheduled.add(task) },
        { task -> scheduled.remove(task) },
        canReveal = { windowCanReveal },
        render = { visible -> renders.add(visible) }
    )

    @Test
    fun nativeWindowTakingFocusBeforeRevealLeavesCompatContentHidden() {
        visibility.onWindowFocusChanged(true)
        val pending = scheduled.single()

        visibility.onWindowFocusChanged(false)
        pending.run() // A callback already dequeued on focus loss must also be invalidated.

        assertTrue(scheduled.isEmpty())
        assertTrue(renders.isEmpty())
        assertFalse(visibility.visible)
    }

    @Test
    fun focusedLegacyWindowRevealsAndCanYieldWithoutBeingRecreated() {
        visibility.onWindowFocusChanged(true)
        scheduled.removeAt(0).run()
        assertTrue(visibility.visible)

        visibility.onWindowFocusChanged(false)
        assertFalse(visibility.visible)
        visibility.onWindowFocusChanged(true)
        assertFalse(visibility.visible)
        scheduled.removeAt(0).run()

        assertEquals(listOf(true, false, true), renders)
        assertTrue(visibility.visible)
    }

    @Test
    fun focusIsRevalidatedBeforeRenderingAndAValidFocusEventCanRevealAgain() {
        visibility.onWindowFocusChanged(true)
        windowCanReveal = false
        scheduled.removeAt(0).run()

        assertFalse(visibility.visible)
        assertTrue(renders.isEmpty())

        windowCanReveal = true
        visibility.onWindowFocusChanged(true)
        scheduled.removeAt(0).run()

        assertTrue(visibility.visible)
        assertEquals(listOf(true), renders)
    }

    @Test
    fun closingWindowDuringFocusReturnDoesNotRevealCompatContent() {
        visibility.onWindowFocusChanged(true)
        scheduled.removeAt(0).run()
        visibility.onWindowFocusChanged(false)
        visibility.onWindowFocusChanged(true)
        val pending = scheduled.single()

        visibility.onWindowFocusChanged(false)
        pending.run()

        assertEquals(listOf(true, false), renders)
    }
}
