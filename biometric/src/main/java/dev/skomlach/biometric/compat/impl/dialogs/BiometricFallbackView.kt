package dev.skomlach.biometric.compat.impl.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.widget.TextViewCompat
import dev.skomlach.biometric.compat.BiometricFallbackAction
import dev.skomlach.biometric.compat.BiometricFallbackOption.Icon
import dev.skomlach.biometric.compat.R
import dev.skomlach.common.misc.SystemStringsHelper
import kotlin.math.roundToInt

internal fun BiometricFallbackAction.label(context: Context): CharSequence = when (this) {
    is BiometricFallbackAction.Custom -> option.text
    BiometricFallbackAction.DeviceCredential -> context.getText(R.string.biometriccompat_use_screen_lock_label)
}

internal fun Context.biometricSheetDp(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal fun Context.biometricSheetColor(): Int =
    systemColor(android.R.color.system_surface_bright_light, android.R.color.system_surface_bright_dark)

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal fun Context.biometricActionColor(): Int =
    systemColor(android.R.color.system_primary_light, android.R.color.system_primary_dark)

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal fun Context.biometricSheetBackground() = GradientDrawable().apply {
    setColor(biometricSheetColor())
    cornerRadius = biometricSheetDp(28).toFloat()
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal fun Button.applySystemFallbackButtonStyle() {
    val medium = SystemStringsHelper.getFromSystem(context, "config_bodyFontFamilyMedium") ?: "sans-serif-medium"
    applyTypography(Typeface.create(medium, Typeface.NORMAL), 14, 20)
    // The SystemUI button uses the View-based Material3 LabelLarge text appearance.
    setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize.roundToInt().toFloat())
    letterSpacing = 0.1f / 14f
    includeFontPadding = true
    isAllCaps = false
    gravity = Gravity.CENTER
    setTextColor(context.biometricActionColor())
    backgroundTintList = null
    background = android.graphics.Color.TRANSPARENT.toDrawable()
    stateListAnimator = null
    minWidth = 0
    minimumWidth = 0
    minHeight = context.biometricSheetDp(48)
    setPaddingRelative(0, 0, 0, 0)
}

/** A second page in the existing protected dialog window, for Android 36.1 and newer. */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
@SuppressLint("ViewConstructor") // Programmatic only. The host must supply actions and navigation callbacks.
internal class BiometricFallbackView(
    context: Context,
    actions: List<BiometricFallbackAction>,
    systemCopy: SystemBiometricDialogResources.FallbackCopy?,
    onBack: () -> Unit,
    onSelected: (BiometricFallbackAction) -> Unit
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        setPaddingRelative(dp(24), dp(12), dp(24), dp(12))

        val titleColor = context.systemColor(
            android.R.color.system_on_surface_light, android.R.color.system_on_surface_dark
        )
        val iconColor = context.systemColor(
            android.R.color.system_on_surface_variant_light, android.R.color.system_on_surface_variant_dark
        )
        val rowColor = context.systemColor(
            android.R.color.system_surface_container_light, android.R.color.system_surface_container_dark
        )
        val backColor = context.systemColor(
            android.R.color.system_surface_container_highest_light, android.R.color.system_surface_container_highest_dark
        )
        val pressedColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(iconColor, 32))
        val heading = systemCopy?.title ?: context.getText(R.string.biometriccompat_verify_another_way_title)
        val rowTypeface = emphasizedFont("variable-body-large-emphasized", "config_bodyFontFamily", 500)
        val headingTypeface = emphasizedFont("variable-title-large-emphasized", "config_headlineFontFamily", 600)

        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            addView(AppCompatImageButton(context).apply {
                setImageResource(R.drawable.bio_fallback_back)
                scaleType = ImageView.ScaleType.CENTER
                imageTintList = ColorStateList.valueOf(iconColor)
                val radius = dp(20).toFloat()
                background = InsetDrawable(ripple(backColor, pressedColor, radius, radius), dp(4))
                setPadding(0, 0, 0, 0)
                contentDescription = systemCopy?.back ?: context.getText(R.string.biometriccompat_fallback_back)
                setOnClickListener { if (isShown) onBack() }
            }, LayoutParams(dp(48), dp(48)))
            addView(AppCompatTextView(context).apply {
                text = heading
                applyTypography(headingTypeface, 22, 28)
                setTextColor(titleColor)
                ViewCompat.setAccessibilityHeading(this, true)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
        }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        actions.forEachIndexed { index, action ->
            val top = dp(if (index == 0) 28 else 4).toFloat()
            val bottom = dp(if (index == actions.lastIndex) 28 else 4).toFloat()
            val row = AppCompatButton(context).apply {
                text = action.label(context)
                isAllCaps = false
                applyTypography(rowTypeface, 16, 24)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(titleColor)
                minimumHeight = dp(56)
                setCompoundDrawablesRelativeWithIntrinsicBounds(action.iconResource(), 0, 0, 0)
                TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(iconColor))
                compoundDrawablePadding = dp(16)
                stateListAnimator = null
                backgroundTintList = null
                background = ripple(rowColor, pressedColor, top, bottom)
                setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
                setOnClickListener { if (isShown) onSelected(action) }
            }
            rows.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (index != 0) topMargin = dp(2)
            })
        }
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(rows)
        },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
    }

    private fun emphasizedFont(alias: String, familyResource: String, weight: Int): Typeface {
        val typeface = Typeface.create(alias, Typeface.NORMAL)
        if (typeface != Typeface.DEFAULT) return typeface
        val family = SystemStringsHelper.getFromSystem(context, familyResource) ?: "sans-serif"
        return Typeface.create(Typeface.create(family, Typeface.NORMAL), weight, false)
    }

    private fun dp(value: Int): Int = context.biometricSheetDp(value)
}

private fun Context.systemColor(light: Int, dark: Int): Int {
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    return getColor(if (night) dark else light)
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private fun TextView.applyTypography(font: Typeface, size: Int, lineHeight: Int) {
    typeface = font
    textSize = size.toFloat()
    includeFontPadding = false
    letterSpacing = 0f
    setLineHeight(TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, lineHeight.toFloat(), resources.displayMetrics
    ).roundToInt())
}

private fun ripple(color: Int, pressed: ColorStateList, top: Float, bottom: Float): RippleDrawable =
    RippleDrawable(pressed, GradientDrawable().apply {
        setColor(color)
        cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
    }, null)

private fun BiometricFallbackAction.iconResource(): Int = when (this) {
    BiometricFallbackAction.DeviceCredential -> R.drawable.bio_fallback_password
    is BiometricFallbackAction.Custom -> when (option.icon) {
        Icon.PASSWORD -> R.drawable.bio_fallback_password
        Icon.QR_CODE -> R.drawable.bio_fallback_qr
        Icon.ACCOUNT -> R.drawable.bio_fallback_account
        Icon.GENERIC -> R.drawable.bio_fallback_generic
        Icon.SETTINGS -> R.drawable.bio_fallback_settings
    }
}
