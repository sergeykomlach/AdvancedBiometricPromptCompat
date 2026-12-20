package dev.skomlach.biometric.compat

import android.annotation.SuppressLint
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast

// The minor-version constant is the comparison threshold. SDK_INT_FULL itself is available on API 36.
@SuppressLint("InlinedApi")
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.BAKLAVA)
internal fun supportsSystemFallbackOptions(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
        Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1

/** An app-provided alternative displayed by the compat biometric prompt. */
data class BiometricFallbackOption @JvmOverloads constructor(
    val text: String,
    val icon: Icon = Icon.GENERIC
) {
    init {
        require(text.isNotBlank()) { "A fallback option needs a label" }
    }

    /** Icon categories supported by the Android 36.1 fallback page. */
    enum class Icon { PASSWORD, QR_CODE, ACCOUNT, GENERIC, SETTINGS }
}

internal sealed interface BiometricFallbackAction {
    data object DeviceCredential : BiometricFallbackAction
    data class Custom(val index: Int, val option: BiometricFallbackOption) : BiometricFallbackAction
}

internal class BiometricFallbackOptions(options: Array<out BiometricFallbackOption>) {
    init {
        require(options.size <= 4) { "At most four custom fallback options are supported" }
    }

    private val customActions = options.mapIndexed { index, option -> BiometricFallbackAction.Custom(index, option) }

    fun visibleActions(
        supportsMultiple: Boolean,
        hasNegativeButton: Boolean,
        allowsDeviceCredential: Boolean
    ): List<BiometricFallbackAction> = when {
        hasNegativeButton -> emptyList()
        !supportsMultiple -> customActions.take(1)
        allowsDeviceCredential -> listOf(BiometricFallbackAction.DeviceCredential) + customActions
        else -> customActions
    }
}
