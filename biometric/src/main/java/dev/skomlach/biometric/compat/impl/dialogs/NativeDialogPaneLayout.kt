package dev.skomlach.biometric.compat.impl.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView

/** Header and auth content scroll independently; the cancel action always stays reachable. */
// Created with the measured pane geometry. It cannot be inflated from XML.
@SuppressLint("ViewConstructor")
internal class NativeDialogPaneLayout(
    context: Context,
    private val twoPane: Boolean,
    private val fingerprintIcon: View?,
    private val headerTopPadding: Int
) : ViewGroup(context) {
    data class Position(
        val iconBottom: Int? = null, val iconSide: Int? = null,
        val authOnLeft: Boolean? = null, val indicatorWidth: Int? = null,
        val headerTopInset: Int = 0
    )

    var maximumHeight: Int = Int.MAX_VALUE
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    var position = Position()
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val bounded = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED || maximumHeight != Int.MAX_VALUE
        val available = minOf(maximumHeight, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED)
            Int.MAX_VALUE else MeasureSpec.getSize(heightMeasureSpec))
        val header = getChildAt(0) as ScrollView
        val auth = getChildAt(1)
        val buttons = getChildAt(2)
        fun measure(view: View, w: Int, h: Int) = view.measure(
            MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(if (bounded) h.coerceAtLeast(0) else 0,
                if (bounded) MeasureSpec.AT_MOST else MeasureSpec.UNSPECIFIED)
        )
        val bodyWidth = if (twoPane) width / 2 else width
        measure(buttons, bodyWidth, available)
        val bodyHeight = (available - buttons.measuredHeight).coerceAtLeast(0)
        // In two-pane SystemUI the actions belong to the text column only.
        val laneWidth = if (twoPane) width - bodyWidth else width
        val iconWidth = fingerprintIcon?.layoutParams?.width ?: 0
        val side = position.iconSide
        val authWidth = if (twoPane && side != null && iconWidth in 1..laneWidth) {
            val inset = side.coerceIn(0, laneWidth - iconWidth)
            val centeredWidth = iconWidth + 2 * minOf(inset, laneWidth - iconWidth - inset)
            minOf(centeredWidth, position.indicatorWidth?.coerceAtLeast(iconWidth) ?: laneWidth)
        } else laneWidth
        measure(auth, authWidth, if (twoPane) available else bodyHeight)
        val offset = position.iconBottom
        if (!twoPane && fingerprintIcon != null && offset != null) {
            // The icon is anchored to the display bottom. Reserve room independently of the indicator.
            val targetHeight = (fingerprintIcon.measuredHeight + offset - buttons.measuredHeight)
                .coerceIn(0, bodyHeight)
            if (auth.measuredHeight < targetHeight) {
                auth.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(targetHeight, MeasureSpec.EXACTLY))
            }
        }
        if (twoPane) {
            // SystemUI lays out from the display top. The floating window starts below the status bar.
            val content = header.getChildAt(0)
            val top = (headerTopPadding - position.headerTopInset).coerceAtLeast(0)
            if (content.paddingTop != top) {
                content.setPaddingRelative(content.paddingStart, top, content.paddingEnd, content.paddingBottom)
            }
        }
        measure(header, bodyWidth, if (twoPane) bodyHeight else (bodyHeight - auth.measuredHeight).coerceAtLeast(0))
        // Leave room for the header on short windows even when the icon alone fills the viewport.
        if (!twoPane && bounded && header.measuredHeight == 0 && bodyHeight > 0) {
            measure(auth, width, bodyHeight / 2)
            measure(header, width, bodyHeight - auth.measuredHeight)
        }
        val height = if (twoPane) {
            // The landscape panel spans the available window, with independently scrolling columns.
            if (bounded) available else maxOf(header.measuredHeight + buttons.measuredHeight, auth.measuredHeight)
        } else header.measuredHeight + auth.measuredHeight + buttons.measuredHeight
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val header = getChildAt(0); val auth = getChildAt(1); val buttons = getChildAt(2)
        val bodyBottom = measuredHeight - buttons.measuredHeight
        if (twoPane) {
            val authOnLeft = position.authOnLeft ?: (layoutDirection == LAYOUT_DIRECTION_RTL)
            val headerLeft = if (authOnLeft) measuredWidth - header.measuredWidth else 0
            header.layout(headerLeft, 0, headerLeft + header.measuredWidth, header.measuredHeight)
            val laneLeft = if (authOnLeft) 0 else header.measuredWidth
            val laneRight = if (authOnLeft) headerLeft else measuredWidth
            val maxLeft = (laneRight - auth.measuredWidth).coerceAtLeast(laneLeft)
            val side = position.iconSide
            val iconWidth = fingerprintIcon?.measuredWidth ?: 0
            val authLeft = if (side != null && iconWidth in 1..auth.measuredWidth) {
                val centered = (auth.measuredWidth - iconWidth) / 2
                val left = if (authOnLeft) side - centered else measuredWidth - side - iconWidth - centered
                left.coerceIn(laneLeft, maxLeft)
            } else laneLeft
            val maxTop = (measuredHeight - auth.measuredHeight).coerceAtLeast(0)
            val bottom = position.iconBottom
            val authTop = if (bottom != null && fingerprintIcon != null) {
                (measuredHeight - bottom - fingerprintIcon.measuredHeight).coerceIn(0, maxTop)
            } else maxTop / 2
            auth.layout(authLeft, authTop, authLeft + auth.measuredWidth, authTop + auth.measuredHeight)
            buttons.layout(headerLeft, bodyBottom, headerLeft + header.measuredWidth, measuredHeight)
        } else {
            header.layout(0, 0, measuredWidth, header.measuredHeight)
            auth.layout(0, header.measuredHeight, measuredWidth, bodyBottom)
            buttons.layout(0, bodyBottom, measuredWidth, measuredHeight)
            fingerprintIcon?.let { icon ->
                // ConstraintLayout rounds a half-pixel center up. LinearLayout truncates it.
                (icon.parent as? FrameLayout)?.translationX =
                    ((auth.measuredWidth - icon.measuredWidth).coerceAtLeast(0) % 2).toFloat()
            }
        }
    }

    override fun generateDefaultLayoutParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
}
