package dev.skomlach.biometric.compat.impl.dialogs

/** Values only: the process cache must never retain a foreign Context, Drawable or View. */
internal data class NativeDialogStyle(
    val source: String,
    val border: Int,
    val corner: Int,
    val gravity: Int,
    val contentWidth: Int?,
    val title: NativeTextStyle,
    val subtitle: NativeTextStyle,
    val description: NativeTextStyle,
    val button: NativeTextStyle,
    val indicator: NativeTextStyle?,
    val iconWidth: Int?,
    val iconHeight: Int?,
    val iconTop: Int,
    val iconBottom: Int,
    val centeredButton: Boolean,
    val outerInsets: NativeInsets = NativeInsets(border, border, border, border),
    val buttonBarHeight: Int? = null,
    val modern: NativeDialogModernStyle? = null,
    val buttonBarPadding: NativeInsets = NativeInsets(),
    // The XML declares 0dp and external code supplies the width: preserve our local card sizing.
    val preserveLocalCardWidth: Boolean = false,
    val widthPolicy: NativeDialogWidth = NativeDialogWidth.RESOURCE
) {
    fun windowWidth(available: Int, fallbackMaxWidth: Int, availableHeight: Int = available): Int {
        val maximum = contentWidth?.let { it.toLong() + outerInsets.start + outerInsets.end } ?: when (widthPolicy) {
            NativeDialogWidth.DISPLAY_WIDTH -> available.toLong()
            NativeDialogWidth.SHORT_EDGE -> minOf(available, availableHeight).toLong()
            NativeDialogWidth.RESOURCE -> if (modern != null || fallbackMaxWidth <= 0) {
                available.toLong()
            } else fallbackMaxWidth.toLong()
        }
        return maximum.coerceIn(1L, available.coerceAtLeast(1).toLong()).toInt()
    }

    fun fitsWindow(width: Int): Boolean = width.toLong() > outerInsets.start.toLong() + outerInsets.end + 1

    fun isValid(density: Float, scaledDensity: Float): Boolean {
        if (!density.isFinite() || density <= 0 || !scaledDensity.isFinite() || scaledDensity <= 0) return false
        fun spacing(value: Int) = value >= 0 && value <= 96 * density
        fun icon(value: Int?) = value == null || value in (12 * density).toInt()..(240 * density).toInt()
        return spacing(border) && spacing(corner) && spacing(iconTop) && spacing(iconBottom) &&
            (gravity == 17 || gravity == 81) &&
            (contentWidth == null || contentWidth in (160 * density).toInt()..(1000 * density).toInt()) &&
            icon(iconWidth) && icon(iconHeight) && outerInsets.isValid(density) &&
            (buttonBarHeight == null || buttonBarHeight in 1..(120 * density).toInt()) &&
            buttonBarPadding.isValid(density) && (buttonBarHeight == null ||
                buttonBarPadding.top.toLong() + buttonBarPadding.bottom < buttonBarHeight) &&
            (modern == null || modern.isValid(density, scaledDensity)) &&
            listOfNotNull(title, subtitle, description, button, indicator).all { it.isValid(density, scaledDensity) }
    }
}

internal enum class NativeDialogWidth { RESOURCE, DISPLAY_WIDTH, SHORT_EDGE }

internal data class NativeDialogModernStyle(
    val twoPane: Boolean,
    val contentPadding: NativeInsets,
    val panelPadding: NativeInsets,
    val logoWidth: Int,
    val logoHeight: Int,
    val logoDescription: NativeTextStyle,
    val buttonMinHeight: Int?,
    val fingerprintGeometry: NativeFingerprintGeometry? = null,
    val fingerprintSensorLabel: String? = null,
    val fingerprintRetryHint: String? = null
) {
    fun isValid(density: Float, scaledDensity: Float) =
        contentPadding.isValid(density) && panelPadding.isValid(density) &&
            logoWidth in 1..(96 * density).toInt() && logoHeight in 1..(96 * density).toInt() &&
            (buttonMinHeight == null || buttonMinHeight in 1..(96 * density).toInt()) &&
            (fingerprintGeometry == null || fingerprintGeometry.isValid(density)) &&
            logoDescription.isValid(density, scaledDensity)
}

internal data class NativeFingerprintGeometry(
    val bottom: Int, val side: Int? = null, val panelWidth: Int? = null, val indicatorWidth: Int? = null
) {
    fun isValid(density: Float) = bottom in 1..(240 * density).toInt() &&
        (side == null || side in 1..(240 * density).toInt()) &&
        (panelWidth == null || panelWidth in 1..(1000 * density).toInt()) &&
        (indicatorWidth == null || indicatorWidth in 1..(640 * density).toInt())
}

internal data class NativeTextStyle(
    val size: Float?,
    val gravity: Int?,
    val padding: NativeInsets,
    val margin: NativeInsets,
    val includeFontPadding: Boolean?,
    val allCaps: Boolean?,
    val textStyle: Int?,
    val fontFamily: String? = null,
    val letterSpacing: Float? = null,
    val lineHeight: Int? = null
) {
    fun isValid(density: Float, scaledDensity: Float): Boolean =
        (size == null || size.isFinite() && size >= 8 * scaledDensity && size <= 48 * scaledDensity) &&
            padding.isValid(density) && margin.isValid(density) &&
            (textStyle == null || textStyle in 0..3) &&
            (letterSpacing == null || letterSpacing in -1f..1f) &&
            (lineHeight == null || lineHeight in 1..(64 * scaledDensity).toInt())
}

internal data class NativeInsets(val start: Int = 0, val top: Int = 0, val end: Int = 0, val bottom: Int = 0) {
    fun isValid(density: Float): Boolean = listOf(start, top, end, bottom).all { it >= 0 && it <= 96 * density }
}
