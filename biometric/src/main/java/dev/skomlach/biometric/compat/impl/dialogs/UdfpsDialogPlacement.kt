package dev.skomlach.biometric.compat.impl.dialogs

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.Surface
import dev.skomlach.biometric.compat.utils.UdfpsSensorLocation
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class DialogBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun intersection(other: DialogBounds): DialogBounds? =
        DialogBounds(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right),
            minOf(bottom, other.bottom)).takeIf { it.width > 0 && it.height > 0 }
}

internal data class UdfpsDialogPlacement(
    val width: Int, val height: Int, val gravity: Int, val xOffset: Int, val yOffset: Int
)

/** WindowManager offsets are relative to the edge selected by gravity, even in RTL. */
internal fun paneOffset(gravity: Int, start: Int, end: Int, horizontal: Boolean): Int {
    val mask = if (horizontal) Gravity.HORIZONTAL_GRAVITY_MASK else Gravity.VERTICAL_GRAVITY_MASK
    return when (gravity and mask) {
        PHYSICAL_LEFT, Gravity.TOP -> start
        PHYSICAL_RIGHT, Gravity.BOTTOM -> end
        else -> start - (start + end) / 2
    }
}

/** Maps the framework's natural-display coordinates into the current logical display. */
internal fun UdfpsSensorLocation.onDisplay(
    naturalWidth: Int, naturalHeight: Int, display: DialogBounds, rotation: Int, clearance: Int
): DialogBounds? {
    if (radius <= 0 || x < radius || y < radius ||
        x >= naturalWidth - radius || y >= naturalHeight - radius) return null
    val landscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    val width = if (landscape) display.height else display.width
    val height = if (landscape) display.width else display.height
    val scale = minOf(width.toDouble() / naturalWidth, height.toDouble() / naturalHeight)
    val sensorX = (x * scale).roundToInt()
    val sensorY = (y * scale).roundToInt()
    val (rotatedX, rotatedY) = when (rotation) {
        Surface.ROTATION_90 -> sensorY to (width - sensorX)
        Surface.ROTATION_180 -> (width - sensorX) to (height - sensorY)
        Surface.ROTATION_270 -> (height - sensorY) to sensorX
        else -> sensorX to sensorY
    }
    val reach = ceil(radius * scale).toInt() + clearance
    val centerX = display.left + rotatedX
    val centerY = display.top + rotatedY
    return DialogBounds(centerX - reach, centerY - reach, centerX + reach, centerY + reach)
}

// The sensor stays on the same physical edge when the interface switches to RTL.
@SuppressLint("RtlHardcoded")
internal const val PHYSICAL_LEFT = Gravity.LEFT
@SuppressLint("RtlHardcoded")
internal const val PHYSICAL_RIGHT = Gravity.RIGHT

/** Fits the whole text and action panel beside the sensor, inside the app's current window. */
internal fun placeUdfpsDialog(
    window: DialogBounds, display: DialogBounds, sensor: DialogBounds?, rotation: Int,
    minWidth: Int, minHeight: Int, onSensorDisplay: Boolean = true
): UdfpsDialogPlacement {
    val preferredEdge = when (rotation) {
        Surface.ROTATION_90 -> PHYSICAL_RIGHT
        Surface.ROTATION_180 -> Gravity.TOP
        Surface.ROTATION_270 -> PHYSICAL_LEFT
        else -> Gravity.BOTTOM
    }
    val occupied = if (onSensorDisplay) {
        // Without sensor coordinates leave the display half nearest the sensor edge open.
        val sensorArea = sensor ?: when (preferredEdge) {
            PHYSICAL_RIGHT -> display.copy(left = display.left + display.width / 2)
            Gravity.TOP -> display.copy(bottom = display.top + display.height / 2)
            PHYSICAL_LEFT -> display.copy(right = display.left + display.width / 2)
            else -> display.copy(top = display.top + display.height / 2)
        }
        window.intersection(sensorArea)
    } else null

    val (edge, area) = if (occupied == null) {
        preferredEdge to window
    } else {
        val candidates = listOf(
            Gravity.BOTTOM to window.copy(bottom = occupied.top),
            Gravity.TOP to window.copy(top = occupied.bottom),
            PHYSICAL_RIGHT to window.copy(right = occupied.left),
            PHYSICAL_LEFT to window.copy(left = occupied.right)
        ).filter { (_, bounds) -> bounds.width > 0 && bounds.height > 0 }
        val usable = candidates.filter { (_, bounds) -> bounds.width >= minWidth && bounds.height >= minHeight }
        usable.firstOrNull { it.first == preferredEdge }
            ?: usable.maxByOrNull { (_, bounds) -> bounds.width.toLong() * bounds.height }
            ?: candidates.maxByOrNull { (_, bounds) -> bounds.width.toLong() * bounds.height }
            ?: (preferredEdge to window)
    }
    val horizontal = edge == PHYSICAL_LEFT || edge == PHYSICAL_RIGHT
    return UdfpsDialogPlacement(
        area.width, area.height,
        edge or (if (horizontal) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL),
        when (edge) {
            PHYSICAL_RIGHT -> window.right - area.right
            PHYSICAL_LEFT -> area.left - window.left
            else -> 0
        },
        when (edge) {
            Gravity.BOTTOM -> window.bottom - area.bottom
            Gravity.TOP -> area.top - window.top
            else -> 0
        }
    )
}
