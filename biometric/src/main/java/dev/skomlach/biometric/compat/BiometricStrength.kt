package dev.skomlach.biometric.compat

import androidx.biometric.BiometricManager.Authenticators

/** Explicit Android sensor classes are system-prompt only. COMPAT preserves provider selection. */
enum class BiometricStrength { COMPAT, CLASS_2, CLASS_3 }

internal data class SystemPromptPolicy(
    val strength: BiometricStrength = BiometricStrength.COMPAT,
    val identityCheck: Boolean = false,
    val confirmationRequired: Boolean = false
) {
    val systemOnly get() = identityCheck || strength != BiometricStrength.COMPAT

    fun allowsSoftwarePreparation(request: BiometricAuthRequest): Boolean =
        !systemOnly && request.provider != BiometricProviderType.HARDWARE

    fun permits(sdk: Int, request: BiometricAuthRequest, setup: Boolean, silent: Boolean): Boolean {
        if (!systemOnly) return true
        if (setup || silent || request.api == BiometricApi.LEGACY_API ||
            request.provider == BiometricProviderType.SOFTWARE) return false
        return sdk >= when {
            identityCheck -> 35
            strength == BiometricStrength.CLASS_3 -> 30
            else -> 28
        }
    }

    fun authenticators(crypto: Boolean): Int = when {
        identityCheck -> Authenticators.BIOMETRIC_STRONG or Authenticators.IDENTITY_CHECK
        crypto || strength == BiometricStrength.CLASS_3 -> Authenticators.BIOMETRIC_STRONG
        else -> Authenticators.BIOMETRIC_WEAK
    }
}
