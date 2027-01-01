package dev.skomlach.common.multiwindow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WindowPaneTest {
    private val window = WindowBoundsPx(0, 0, 1800, 1200)
    private val safe = WindowInsetsPx(40, 30, 20, 60)

    @Test fun edgeToEdgeHostStopsAtHingeEvenWithAnInternalNavigationBarInset() {
        val frame = WindowBoundsPx(0, 0, 2208, 1840)
        val bars = WindowInsetsPx(0, 74, 0, 84)
        val top = requireNotNull(windowPane(frame, bars, listOf(WindowBoundsPx(0, 880, 2208, 80))))
        assertEquals(WindowInsetsPx(0, 0, 0, 960), top.paneMargins(frame, bars, edgeToEdge = true))
        assertEquals(WindowInsetsPx(0, 0, 0, 876), top.paneMargins(frame, bars, edgeToEdge = false))
        val right = requireNotNull(windowPane(window, safe, listOf(WindowBoundsPx(860, 0, 80, 1200))))
        assertEquals(WindowInsetsPx(940, 0, 0, 0), right.paneMargins(window, safe, edgeToEdge = true))
        assertEquals(WindowInsetsPx(900, 0, 0, 0), right.paneMargins(window, safe, edgeToEdge = false))
    }

    @Test fun bookAvoidsTheWholeHingeAndAccountsForCutouts() {
        assertEquals(WindowBoundsPx(940, 30, 840, 1110),
            windowPane(window, safe, listOf(WindowBoundsPx(860, 0, 80, 1200))))
    }

    @Test fun tabletopAndBookSupportZeroThicknessSeparatingFolds() {
        assertEquals(WindowBoundsPx(0, 600, 1800, 600),
            windowPane(window, WindowInsetsPx.EMPTY, listOf(WindowBoundsPx(0, 600, 1800, 0))))
        assertEquals(WindowBoundsPx(0, 0, 900, 1200),
            windowPane(window, WindowInsetsPx.EMPTY, listOf(WindowBoundsPx(900, 0, 0, 1200))))
    }

    @Test fun noSeparatorDoesNotConstrainOrdinaryOrResizedWindows() {
        for ((width, height) in listOf(720 to 720, 240 to 1800, 2400 to 360)) {
            val frame = WindowBoundsPx(0, 0, width, height)
            assertNull(windowPane(frame, safe, emptyList()))
            assertNull(windowPane(frame, safe, listOf(
                WindowBoundsPx(0, 0, 0, height), WindowBoundsPx(width + 1, 0, 0, height),
                WindowBoundsPx(0, 200, 40, 20))))
        }
    }

    @Test fun multipleHingesNeverLeaveAnotherGapInsideTheSelectedPane() {
        val folds = listOf(WindowBoundsPx(510, 0, 20, 1200), WindowBoundsPx(1300, 0, 30, 1200))
        val expected = WindowBoundsPx(530, 30, 770, 1110)
        assertEquals(expected, windowPane(window, safe, folds))
        assertEquals(expected, windowPane(window, safe, folds.reversed()))
    }
}
