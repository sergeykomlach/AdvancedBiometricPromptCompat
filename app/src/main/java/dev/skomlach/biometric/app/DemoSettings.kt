package dev.skomlach.biometric.app

import android.content.SharedPreferences
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.common.storage.SharedPreferenceProvider

internal val demoSettings get() = SharedPreferenceProvider.getPreferences("app_settings")

internal data class PromptSettings(val silent: Boolean, val crypto: Boolean, val credentials: Boolean)

internal fun SharedPreferences.promptSettings(): PromptSettings {
    val values = all
    return PromptSettings(values["silent"] == true, values["crypto"] == true, values["allowDeviceCredentials"] != false)
}

internal fun BiometricAuthRequest.allowsCredentials(enabled: Boolean) =
    enabled && provider != BiometricProviderType.SOFTWARE

/** A dialog can update the same preferences while the underlying Fragment remains resumed. */
internal fun LifecycleOwner.observeDemoSettings(onChange: (String?) -> Unit) {
    lifecycle.addObserver(object : DefaultLifecycleObserver, SharedPreferences.OnSharedPreferenceChangeListener {
        private val prefs = demoSettings
        override fun onCreate(owner: LifecycleOwner) = prefs.registerOnSharedPreferenceChangeListener(this)
        override fun onDestroy(owner: LifecycleOwner) = prefs.unregisterOnSharedPreferenceChangeListener(this)
        override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) = onChange(key)
    })
}
