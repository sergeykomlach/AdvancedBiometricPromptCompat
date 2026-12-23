package dev.skomlach.biometric.app

import androidx.lifecycle.ViewModelStoreOwner
import dev.skomlach.biometric.bridge.BiometricBridgeHost
import dev.skomlach.biometric.compat.BiometricPromptCompat
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData

internal interface DemoHost : BiometricBridgeHost, ViewModelStoreOwner {
    override fun configureBiometricPrompt(builder: BiometricPromptCompat.Builder, setup: Boolean) {
        val options = demoSettings.promptSettings()
        // The client may still be waiting for the latest state event when its launch reaches Android.
        check(setup || demoRoutes.consume(builder.getBiometricAuthRequest(), options))
        if (options.silent) builder.enableSilentAuth()
    }
}

/** Only the Dart and JavaScript hosts need a serializable snapshot. */
internal fun DemoState.toBridgeMap(): Map<String, Any> = mapOf(
    "device" to device, "message" to message, "result" to result, "pending" to pending,
    "version" to version,
    "settings" to settings.map {
        mapOf("key" to it.key, "label" to it.label, "checked" to it.checked)
    },
    "actions" to actions,
    "requests" to requests.map { mapOf("key" to it.key, "api" to it.api.name, "type" to it.type.name) }
)

internal fun BiometricAuthRequestData.toBridgeOptions(): Map<String, Any?> = mapOf(
    "api" to biometricAuthRequest.api.name, "type" to biometricAuthRequest.type.name,
    "provider" to biometricAuthRequest.provider.name, "confirmation" to biometricAuthRequest.confirmation.name,
    "allowDeviceCredential" to allowDeviceCredentialsFallback,
    "title" to title, "subtitle" to subtitle, "description" to description
)
