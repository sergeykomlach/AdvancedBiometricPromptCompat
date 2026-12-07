package dev.skomlach.biometric.compat.impl

import android.os.Build
import dev.skomlach.biometric.compat.AuthenticationUiOwner
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.engine.core.interfaces.BiometricModule
import dev.skomlach.biometric.compat.engine.internal.SoftwareBiometricModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.API23FingerprintModule
import dev.skomlach.biometric.compat.engine.internal.fingerprint.SoterFingerprintUnlockModule
import dev.skomlach.biometric.compat.utils.DevicesWithKnownBugs
import dev.skomlach.biometric.compat.utils.FingerprintSensorEvidence
import dev.skomlach.biometric.compat.utils.FingerprintSensorPlacement

internal enum class AuthenticationUiBackend { FRAMEWORK_FINGERPRINT, SOFTWARE, OTHER_LEGACY }

internal data class AuthenticationUiDecision(
    val owner: AuthenticationUiOwner,
    val evidence: String
) {
    val allowsSilentFingerprint: Boolean get() = owner == AuthenticationUiOwner.COMPAT
}

internal fun resolveAuthenticationUiOwner(
    backend: AuthenticationUiBackend,
    missingSystemUi: Boolean,
    placement: FingerprintSensorPlacement = FingerprintSensorPlacement.UNKNOWN,
    frameworkOverride: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    verifiedFrameworkOwner: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    supportsSystemPrompt: Boolean = true,
    singleFingerprint: Boolean = true
): AuthenticationUiDecision {
    if (!singleFingerprint) {
        return AuthenticationUiDecision(AuthenticationUiOwner.COMPAT, "compat-required-for-mixed-request")
    }
    if (backend == AuthenticationUiBackend.SOFTWARE) {
        return AuthenticationUiDecision(AuthenticationUiOwner.COMPAT, "software-backend")
    }
    if (missingSystemUi && backend != AuthenticationUiBackend.OTHER_LEGACY) {
        return AuthenticationUiDecision(AuthenticationUiOwner.COMPAT, "system-ui-unavailable")
    }
    if (backend == AuthenticationUiBackend.FRAMEWORK_FINGERPRINT) {
        if (frameworkOverride != AuthenticationUiOwner.UNKNOWN) {
            return AuthenticationUiDecision(frameworkOverride, "integration-framework-override")
        }
        if (verifiedFrameworkOwner != AuthenticationUiOwner.UNKNOWN) {
            return AuthenticationUiDecision(verifiedFrameworkOwner, "verified-local-runtime-profile")
        }
        if (placement == FingerprintSensorPlacement.UNDER_DISPLAY) {
            return AuthenticationUiDecision(AuthenticationUiOwner.SYSTEM, "legacy-udfps-compatibility")
        }
        if (!supportsSystemPrompt) {
            return AuthenticationUiDecision(AuthenticationUiOwner.COMPAT, "pre-biometric-prompt-framework-fingerprint")
        }
    }
    return AuthenticationUiDecision(AuthenticationUiOwner.UNKNOWN, "no-verified-backend-ui-contract")
}

internal data class LegacyFingerprintUi(
    val module: BiometricModule,
    val sensor: FingerprintSensorEvidence?,
    val decision: AuthenticationUiDecision
) {
    val owner: AuthenticationUiOwner get() = decision.owner
    val usesUnderDisplayLayout: Boolean get() = sensor?.placement == FingerprintSensorPlacement.UNDER_DISPLAY
}

internal fun resolveLegacyFingerprintUi(
    module: BiometricModule,
    missingSystemUi: Boolean,
    frameworkOverride: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    verifiedFrameworkOwner: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    singleFingerprint: Boolean = true
): LegacyFingerprintUi {
    val backend = when {
        module is SoftwareBiometricModule -> AuthenticationUiBackend.SOFTWARE
        module is API23FingerprintModule || module is SoterFingerprintUnlockModule ->
            AuthenticationUiBackend.FRAMEWORK_FINGERPRINT
        else -> AuthenticationUiBackend.OTHER_LEGACY
    }
    val sensor = if (backend == AuthenticationUiBackend.SOFTWARE) null else DevicesWithKnownBugs.fingerprintSensor
    val decision = resolveAuthenticationUiOwner(
        backend, missingSystemUi, sensor?.placement ?: FingerprintSensorPlacement.UNKNOWN,
        frameworkOverride, verifiedFrameworkOwner,
        supportsSystemPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
        singleFingerprint = singleFingerprint
    )
    return LegacyFingerprintUi(module, sensor, decision)
}

internal fun silentAuthTypes(
    types: Set<BiometricType>,
    confirmation: BiometricConfirmation,
    fingerprintUi: AuthenticationUiDecision?
): Set<BiometricType> {
    if (BiometricType.BIOMETRIC_FINGERPRINT !in types || fingerprintUi?.allowsSilentFingerprint == true) return types
    return if (confirmation == BiometricConfirmation.ALL) emptySet() else types - BiometricType.BIOMETRIC_FINGERPRINT
}
