package dev.skomlach.biometric.compat.impl.dialogs

import android.view.Gravity
import android.view.Surface
import dev.skomlach.biometric.compat.utils.UdfpsSensorLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UdfpsDialogPlacementTest {
    private val display = DialogBounds(0, 0, 1080, 2400)
    private val task = DialogBounds(0, 80, 1080, 2337)
    private val sensor = UdfpsSensorLocation(540, 2000, 80)

    @Test fun sheetOffsetsUseTheSelectedPhysicalPaneEvenForCenteredContent() {
        assertEquals(-470, paneOffset(Gravity.BOTTOM, 0, 940, true))
        assertEquals(470, paneOffset(Gravity.CENTER_HORIZONTAL, 940, 0, true))
        assertEquals(640, paneOffset(Gravity.BOTTOM, 0, 640, false))
        assertEquals(0, paneOffset(Gravity.BOTTOM, 640, 0, false))
        assertEquals(630, paneOffset(Gravity.TOP, 630, 0, false))
        assertEquals(900, paneOffset(Gravity.RIGHT, 0, 900, true))
    }

    @Test fun bookPaneOnlyReservesASensorThatIntersectsThatPane() {
        val display = DialogBounds(0, 0, 1800, 1200)
        val pane = DialogBounds(940, 30, 1780, 1140)
        val left = DialogBounds(400, 920, 520, 1040)
        val right = DialogBounds(1300, 920, 1420, 1040)
        val clear = placeUdfpsDialog(pane, display, left, Surface.ROTATION_0, 320, 192)
        assertEquals(1110, clear.height)
        assertEquals(0, clear.yOffset)
        val constrained = placeUdfpsDialog(pane, display, right, Surface.ROTATION_0, 320, 192)
        assertEquals(840, constrained.width)
        assertEquals(890, constrained.height)
        assertEquals(220, constrained.yOffset)
    }

    @Test fun portraitPlacesVisibleContentAboveTheSensorIncludingClearance() {
        val bounds = sensor.onDisplay(1080, 2400, display, Surface.ROTATION_0, 8)
        val placement = placeUdfpsDialog(task, display, bounds, Surface.ROTATION_0, 480, 280)
        assertEquals(UdfpsDialogPlacement(1080, 1832, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 425), placement)
    }

    @Test fun landscapeMirrorsThePanelNextToTheSensorForBothRotations() {
        val landscape = DialogBounds(0, 0, 2400, 1080)
        val window = DialogBounds(0, 0, 2400, 1017)
        val right = sensor.onDisplay(1080, 2400, landscape, Surface.ROTATION_90, 8)
        val left = sensor.onDisplay(1080, 2400, landscape, Surface.ROTATION_270, 8)
        assertEquals(
            UdfpsDialogPlacement(1912, 1017, Gravity.RIGHT or Gravity.CENTER_VERTICAL, 488, 0),
            placeUdfpsDialog(window, landscape, right, Surface.ROTATION_90, 480, 280)
        )
        assertEquals(
            UdfpsDialogPlacement(1912, 1017, Gravity.LEFT or Gravity.CENTER_VERTICAL, 488, 0),
            placeUdfpsDialog(window, landscape, left, Surface.ROTATION_270, 480, 280)
        )
    }

    @Test fun scaledAndUpsideDownDisplayKeepsTheSensorClear() {
        val smaller = DialogBounds(0, 0, 720, 1600)
        val bounds = sensor.onDisplay(1080, 2400, smaller, Surface.ROTATION_180, 8)
        assertEquals(DialogBounds(298, 205, 422, 329), bounds)
        val placement = placeUdfpsDialog(smaller, smaller, bounds, Surface.ROTATION_180, 300, 150)
        assertEquals(UdfpsDialogPlacement(720, 1271, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 329), placement)
    }

    @Test fun upperSplitScreenKeepsItsEntireWindowWhenTheSensorIsOutside() {
        val upper = DialogBounds(0, 80, 1080, 1100)
        val bounds = sensor.onDisplay(1080, 2400, display, Surface.ROTATION_0, 8)
        val expected = UdfpsDialogPlacement(1080, 1020, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0)
        assertEquals(expected, placeUdfpsDialog(upper, display, bounds, Surface.ROTATION_0, 480, 280))
        assertEquals(expected, placeUdfpsDialog(upper, display, null, Surface.ROTATION_0, 480, 280))
    }

    @Test fun invalidCoordinatesAreIgnoredAndExternalDisplayKeepsItsOwnFrame() {
        assertNull(sensor.onDisplay(800, 1400, display, Surface.ROTATION_0, 8))
        val fallback = placeUdfpsDialog(task, display, null, Surface.ROTATION_0, 480, 280)
        assertEquals(1120, fallback.height)
        assertEquals(1137, fallback.yOffset)
        val external = placeUdfpsDialog(task, display, null, Surface.ROTATION_0, 480, 280, onSensorDisplay = false)
        assertEquals(task.height, external.height)
        assertEquals(0, external.yOffset)
    }
}
