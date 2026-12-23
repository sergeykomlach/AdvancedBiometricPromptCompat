package dev.skomlach.biometric.compat.auth

import dev.skomlach.biometric.compat.BiometricApi
import dev.skomlach.biometric.compat.BiometricAuthRequest
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricProviderType
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.auth.helpers.BiometricAuthRequestData

/** Builds a compat launcher request. Unspecified selectors retain [BiometricAuthRequest.default]. */
fun biometricRequest(
    type: BiometricType? = null,
    provider: BiometricProviderType? = null,
    api: BiometricApi? = null,
    confirmation: BiometricConfirmation? = null,
    title: String? = null,
    subtitle: String? = null,
    description: String? = null,
    allowDeviceCredentialsFallback: Boolean = false
): BiometricAuthRequestData {
    var selector = BiometricAuthRequest.default()
    if (type != null) selector = selector.withType(type)
    if (provider != null) selector = selector.withProvider(provider)
    if (api != null) selector = selector.withApi(api)
    if (confirmation != null) selector = selector.withConfirmation(confirmation)
    return BiometricAuthRequestData(
        title = title,
        subtitle = subtitle,
        description = description,
        allowDeviceCredentialsFallback = allowDeviceCredentialsFallback,
        biometricAuthRequest = selector
    )
}
