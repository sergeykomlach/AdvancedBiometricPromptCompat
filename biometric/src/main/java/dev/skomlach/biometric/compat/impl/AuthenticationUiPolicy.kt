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

private const val VERIFIED_FRAMEWORK_PROFILE = "verified-local-runtime-profile"

internal enum class AuthenticationUiBackend { SYSTEM_PROMPT, FRAMEWORK_FINGERPRINT, SOFTWARE, OTHER_LEGACY }

internal data class AuthenticationUiDecision(
    val owner: AuthenticationUiOwner,
    val evidence: String,
    val backend: AuthenticationUiBackend
) {
    val hideCompatWhenUnfocused: Boolean get() = owner == AuthenticationUiOwner.UNKNOWN &&
            backend == AuthenticationUiBackend.FRAMEWORK_FINGERPRINT
    val allowsSilentFingerprint: Boolean get() = owner == AuthenticationUiOwner.COMPAT &&
            backend != AuthenticationUiBackend.SYSTEM_PROMPT
}

internal fun resolveAuthenticationUiOwner(
    backend: AuthenticationUiBackend,
    missingSystemUi: Boolean,
    placement: FingerprintSensorPlacement = FingerprintSensorPlacement.UNKNOWN,
    frameworkOverride: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    verifiedFrameworkOwner: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    supportsSystemPrompt: Boolean = true
): AuthenticationUiDecision {
    fun decision(owner: AuthenticationUiOwner, evidence: String) = AuthenticationUiDecision(owner, evidence, backend)
    if (backend == AuthenticationUiBackend.SOFTWARE) {
        return decision(AuthenticationUiOwner.COMPAT, "software-backend")
    }
    if (missingSystemUi && backend != AuthenticationUiBackend.OTHER_LEGACY) {
        return decision(AuthenticationUiOwner.COMPAT, "system-ui-unavailable")
    }
    if (backend == AuthenticationUiBackend.SYSTEM_PROMPT) {
        return decision(AuthenticationUiOwner.SYSTEM, "system-biometric-prompt")
    }
    if (backend == AuthenticationUiBackend.FRAMEWORK_FINGERPRINT) {
        if (frameworkOverride != AuthenticationUiOwner.UNKNOWN) {
            return decision(frameworkOverride, "integration-framework-override")
        }
        if (verifiedFrameworkOwner != AuthenticationUiOwner.UNKNOWN) {
            return decision(verifiedFrameworkOwner, VERIFIED_FRAMEWORK_PROFILE)
        }
        if (placement == FingerprintSensorPlacement.UNDER_DISPLAY) {
            return decision(AuthenticationUiOwner.SYSTEM, "legacy-udfps-compatibility")
        }
        if (!supportsSystemPrompt) {
            return decision(AuthenticationUiOwner.COMPAT, "pre-biometric-prompt-framework-fingerprint")
        }
    }
    return decision(AuthenticationUiOwner.UNKNOWN, "no-verified-backend-ui-contract")
}

internal data class LegacyFingerprintUi(
    val module: BiometricModule,
    val sensor: FingerprintSensorEvidence?,
    val decision: AuthenticationUiDecision
) {
    val owner: AuthenticationUiOwner get() = decision.owner
    val usesUnderDisplayLayout: Boolean get() = sensor?.placement == FingerprintSensorPlacement.UNDER_DISPLAY

    // FingerprintService bridges third-party FingerprintManager calls through BiometricPrompt
    // for under-display sensors from S and side sensors from U. A UI override alone isn't proof.
    @JvmSynthetic
    internal fun usesFingerprintPromptBridge(sdk: Int): Boolean {
        if (module !is API23FingerprintModule || sdk < Build.VERSION_CODES.S ||
            owner == AuthenticationUiOwner.COMPAT || sensor?.conflicting == true
        ) return false
        if (decision.evidence == VERIFIED_FRAMEWORK_PROFILE && owner == AuthenticationUiOwner.SYSTEM) return true
        return usesUnderDisplayLayout ||
            (sensor?.placement == FingerprintSensorPlacement.SIDE && sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    }
}

/** A deferred backend can be considered without committing to its current window mode. */
internal class LegacyFingerprintUiStage {
    private var activeUi: LegacyFingerprintUi? = null

    fun resolve(module: BiometricModule, readCurrentUi: () -> LegacyFingerprintUi): LegacyFingerprintUi =
        activeUi?.takeIf { it.module === module } ?: readCurrentUi()

    fun start(ui: LegacyFingerprintUi) {
        activeUi = ui
    }

    fun finish() {
        activeUi = null
    }
}

internal fun resolveLegacyFingerprintUi(
    module: BiometricModule,
    missingSystemUi: Boolean,
    frameworkOverride: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    verifiedFrameworkOwner: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN,
    readSensor: () -> FingerprintSensorEvidence? = { DevicesWithKnownBugs.fingerprintSensor }
): LegacyFingerprintUi {
    val backend = when {
        module is SoftwareBiometricModule -> AuthenticationUiBackend.SOFTWARE
        module is API23FingerprintModule || module is SoterFingerprintUnlockModule ->
            AuthenticationUiBackend.FRAMEWORK_FINGERPRINT
        else -> AuthenticationUiBackend.OTHER_LEGACY
    }
    val sensor = if (backend == AuthenticationUiBackend.SOFTWARE) null else readSensor()
    val decision = resolveAuthenticationUiOwner(
        backend, missingSystemUi, sensor?.placement ?: FingerprintSensorPlacement.UNKNOWN,
        frameworkOverride, verifiedFrameworkOwner,
        supportsSystemPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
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

internal data class SilentAuthStage(
    val types: Set<BiometricType>,
    val fingerprintModule: BiometricModule?,
    val skipsFingerprint: Boolean
)

internal fun planSilentAuthStage(
    types: Set<BiometricType>,
    confirmation: BiometricConfirmation,
    fingerprintUi: LegacyFingerprintUi?
): SilentAuthStage {
    val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
    val eligible = silentAuthTypes(types, confirmation, fingerprintUi?.decision)
    return SilentAuthStage(
        eligible,
        fingerprintUi?.module?.takeIf { fingerprint in eligible },
        confirmation == BiometricConfirmation.ANY && fingerprint in types && fingerprint !in eligible
    )
}

internal fun legacyTypesDuringSystemPrompt(
    types: List<BiometricType>,
    fingerprintOwner: AuthenticationUiOwner?
): List<BiometricType> = if (fingerprintOwner == AuthenticationUiOwner.SYSTEM) {
    types - BiometricType.BIOMETRIC_FINGERPRINT
} else types
