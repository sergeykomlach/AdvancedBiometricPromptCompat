package dev.skomlach.biometric.compat.impl

import dev.skomlach.biometric.compat.AuthenticationUiOwner
import dev.skomlach.biometric.compat.BiometricConfirmation
import dev.skomlach.biometric.compat.BiometricType
import dev.skomlach.biometric.compat.utils.BiometricUiAvailability
import dev.skomlach.biometric.compat.utils.FingerprintSensorPlacement
import dev.skomlach.biometric.compat.utils.SystemBiometricUiStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthenticationUiPolicyTest {
    private val fingerprint = BiometricType.BIOMETRIC_FINGERPRINT
    private val voice = BiometricType.BIOMETRIC_VOICE

    private fun decision(
        backend: AuthenticationUiBackend = AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
        placement: FingerprintSensorPlacement = FingerprintSensorPlacement.SIDE,
        missing: Boolean = false,
        override: AuthenticationUiOwner = AuthenticationUiOwner.UNKNOWN
    ) = resolveAuthenticationUiOwner(backend, missing, placement, override)

    @Test fun sideSensorDoesNotProveSystemUi() {
        assertEquals(AuthenticationUiOwner.UNKNOWN, decision().owner)
        assertTrue(decision().hideCompatWhenUnfocused)
    }

    @Test fun verifiedFrameworkOverrideChoosesSystemUi() {
        assertEquals(AuthenticationUiOwner.SYSTEM, decision(override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun frameworkOverrideCannotHideSoftwareUi() {
        assertEquals(AuthenticationUiOwner.COMPAT,
            decision(backend = AuthenticationUiBackend.SOFTWARE, override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun verifiedSystemFingerprintWaitsWhileNativeUiIsActive() {
        val types = listOf(fingerprint, voice)
        assertEquals(listOf(voice), legacyTypesDuringSystemPrompt(types, AuthenticationUiOwner.SYSTEM))
        assertEquals(types, legacyTypesDuringSystemPrompt(types, AuthenticationUiOwner.COMPAT))
    }

    @Test fun frameworkOverrideDoesNotApplyToOemBackend() {
        assertEquals(AuthenticationUiOwner.UNKNOWN,
            decision(backend = AuthenticationUiBackend.OTHER_LEGACY, override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun missingSystemUiWinsOverOverrideAndPlacement() {
        val result = decision(missing = true,
            placement = FingerprintSensorPlacement.UNDER_DISPLAY, override = AuthenticationUiOwner.SYSTEM)
        assertEquals(AuthenticationUiOwner.COMPAT, result.owner)
        assertFalse(result.hideCompatWhenUnfocused)
    }

    @Test fun existingUdfpsCompatibilityIsPreserved() {
        assertEquals(AuthenticationUiOwner.SYSTEM,
            decision(placement = FingerprintSensorPlacement.UNDER_DISPLAY).owner)
    }

    @Test fun underDisplayPlacementCannotHideTheDialogForAnUnverifiedBackend() {
        val result = decision(backend = AuthenticationUiBackend.OTHER_LEGACY,
            placement = FingerprintSensorPlacement.UNDER_DISPLAY)
        assertEquals(AuthenticationUiOwner.UNKNOWN, result.owner)
        assertFalse(result.hideCompatWhenUnfocused)
    }

    @Test fun explicitCompatCanDisableFrameworkUdfpsCompatibility() {
        val result = decision(placement = FingerprintSensorPlacement.UNDER_DISPLAY,
            override = AuthenticationUiOwner.COMPAT)
        assertEquals(AuthenticationUiOwner.COMPAT, result.owner)
        assertFalse(result.hideCompatWhenUnfocused)
    }

    @Test fun nextSoftwareStageDoesNotInheritSystemOwnership() {
        assertEquals(AuthenticationUiOwner.SYSTEM, decision(override = AuthenticationUiOwner.SYSTEM).owner)
        assertEquals(AuthenticationUiOwner.COMPAT, decision(backend = AuthenticationUiBackend.SOFTWARE,
            override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun directPromptOwnershipDoesNotDependOnLegacyProfile() {
        assertEquals(AuthenticationUiOwner.SYSTEM, decision(backend = AuthenticationUiBackend.SYSTEM_PROMPT,
            override = AuthenticationUiOwner.COMPAT).owner)
        assertEquals(AuthenticationUiOwner.COMPAT,
            decision(backend = AuthenticationUiBackend.SYSTEM_PROMPT, missing = true).owner)
    }

    @Test fun silentFingerprintRequiresConfirmedCompatOwnership() {
        val types = setOf(fingerprint)
        assertEquals(types, silentAuthTypes(types, BiometricConfirmation.ANY,
            decision(override = AuthenticationUiOwner.COMPAT)))
        for (ui in listOf(decision(override = AuthenticationUiOwner.SYSTEM), decision(), null)) {
            assertTrue(silentAuthTypes(types, BiometricConfirmation.ANY, ui).isEmpty())
        }
    }

    @Test fun ordinaryFrameworkFingerprintWorksSilentlyBeforeAndroidNineWithoutAProfile() {
        val ui = resolveAuthenticationUiOwner(
            AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
            missingSystemUi = false,
            supportsSystemPrompt = false
        )
        assertEquals(AuthenticationUiOwner.COMPAT, ui.owner)
        assertEquals(setOf(fingerprint), silentAuthTypes(setOf(fingerprint), BiometricConfirmation.ANY, ui))
    }

    @Test fun olderFrameworkFingerprintStillHonorsVerifiedSystemUiAndUnderDisplayPlacement() {
        val verifiedOwner = resolveAuthenticationUiOwner(
            AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
            missingSystemUi = false,
            verifiedFrameworkOwner = AuthenticationUiOwner.SYSTEM,
            supportsSystemPrompt = false
        )
        val underDisplay = resolveAuthenticationUiOwner(
            AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
            missingSystemUi = false,
            placement = FingerprintSensorPlacement.UNDER_DISPLAY,
            supportsSystemPrompt = false
        )
        assertFalse(verifiedOwner.allowsSilentFingerprint)
        assertFalse(underDisplay.allowsSilentFingerprint)
    }

    @Test fun compatibilityWorkaroundKeepsTheDialogWithoutAdmittingSilentFingerprint() {
        val status = SystemBiometricUiStatus(BiometricUiAvailability.UNKNOWN, missingWithWorkarounds = true)
        val dialogUi = decision(missing = status.isMissing(forSilentAuth = false))
        val silentUi = decision(missing = status.isMissing(forSilentAuth = true))

        assertEquals(AuthenticationUiOwner.COMPAT, dialogUi.owner)
        assertTrue(silentAuthTypes(setOf(fingerprint), BiometricConfirmation.ANY, silentUi).isEmpty())
    }

    @Test fun disabledProviderStillAllowsSilentFrameworkFingerprint() {
        val status = SystemBiometricUiStatus(BiometricUiAvailability.UNAVAILABLE, missingWithWorkarounds = true)
        val silentUi = decision(missing = status.isMissing(forSilentAuth = true))

        assertEquals(setOf(fingerprint), silentAuthTypes(setOf(fingerprint), BiometricConfirmation.ANY, silentUi))
    }

    @Test fun silentAnyKeepsIndependentRoutesAndSilentAllKeepsRequirements() {
        val types = setOf(fingerprint, voice)
        val ui = decision(override = AuthenticationUiOwner.SYSTEM)
        assertEquals(setOf(voice), silentAuthTypes(types, BiometricConfirmation.ANY, ui))
        assertTrue(silentAuthTypes(types, BiometricConfirmation.ALL, ui).isEmpty())
    }

    @Test fun directFingerprintPromptCannotRunSilentWithACompatFallback() {
        val ui = decision(backend = AuthenticationUiBackend.SYSTEM_PROMPT, missing = true)
        assertEquals(AuthenticationUiOwner.COMPAT, ui.owner)
        assertTrue(silentAuthTypes(setOf(fingerprint), BiometricConfirmation.ANY, ui).isEmpty())
    }

    @Test fun unverifiedLegacyBackendKeepsItsExistingParallelStart() {
        val types = listOf(fingerprint, voice)
        assertEquals(types, legacyTypesDuringSystemPrompt(types, AuthenticationUiOwner.UNKNOWN))
        assertEquals(types, legacyTypesDuringSystemPrompt(types, null))
    }
}
