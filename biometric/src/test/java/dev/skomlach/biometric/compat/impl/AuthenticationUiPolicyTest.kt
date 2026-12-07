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
    }

    @Test fun verifiedFrameworkOverrideChoosesSystemUi() {
        assertEquals(AuthenticationUiOwner.SYSTEM, decision(override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun frameworkOverrideCannotHideSoftwareUi() {
        assertEquals(AuthenticationUiOwner.COMPAT,
            decision(backend = AuthenticationUiBackend.SOFTWARE, override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun frameworkOverrideCannotHideMixedRequestUi() {
        val result = resolveAuthenticationUiOwner(
            AuthenticationUiBackend.FRAMEWORK_FINGERPRINT,
            missingSystemUi = false,
            frameworkOverride = AuthenticationUiOwner.SYSTEM,
            singleFingerprint = false
        )
        assertEquals(AuthenticationUiOwner.COMPAT, result.owner)
    }

    @Test fun frameworkOverrideDoesNotApplyToOemBackend() {
        assertEquals(AuthenticationUiOwner.UNKNOWN,
            decision(backend = AuthenticationUiBackend.OTHER_LEGACY, override = AuthenticationUiOwner.SYSTEM).owner)
    }

    @Test fun missingSystemUiWinsOverOverrideAndPlacement() {
        val result = decision(missing = true,
            placement = FingerprintSensorPlacement.UNDER_DISPLAY, override = AuthenticationUiOwner.SYSTEM)
        assertEquals(AuthenticationUiOwner.COMPAT, result.owner)
    }

    @Test fun existingUdfpsCompatibilityIsPreserved() {
        assertEquals(AuthenticationUiOwner.SYSTEM,
            decision(placement = FingerprintSensorPlacement.UNDER_DISPLAY).owner)
    }

    @Test fun underDisplayPlacementCannotHideTheDialogForAnUnverifiedBackend() {
        val result = decision(backend = AuthenticationUiBackend.OTHER_LEGACY,
            placement = FingerprintSensorPlacement.UNDER_DISPLAY)
        assertEquals(AuthenticationUiOwner.UNKNOWN, result.owner)
    }

    @Test fun explicitCompatCanDisableFrameworkUdfpsCompatibility() {
        val result = decision(placement = FingerprintSensorPlacement.UNDER_DISPLAY,
            override = AuthenticationUiOwner.COMPAT)
        assertEquals(AuthenticationUiOwner.COMPAT, result.owner)
    }

    @Test fun nextSoftwareStageDoesNotInheritSystemOwnership() {
        assertEquals(AuthenticationUiOwner.SYSTEM, decision(override = AuthenticationUiOwner.SYSTEM).owner)
        assertEquals(AuthenticationUiOwner.COMPAT, decision(backend = AuthenticationUiBackend.SOFTWARE,
            override = AuthenticationUiOwner.SYSTEM).owner)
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
}
