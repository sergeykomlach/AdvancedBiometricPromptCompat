package dev.skomlach.biometric.compat

import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.HostMode
import dev.skomlach.biometric.compat.FrameworkFingerprintUiProfile.WindowMode
import dev.skomlach.biometric.compat.impl.AuthenticationUiBackend
import dev.skomlach.biometric.compat.impl.resolveAuthenticationUiOwner
import dev.skomlach.biometric.compat.utils.FingerprintSensorPlacement
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameworkFingerprintUiProfileTest {
    @Test fun matchingRuntimeUsesExplicitRecord() {
        assertEquals(AuthenticationUiOwner.SYSTEM, resolveRecordedFingerprintUiOwner("firmware/provider1", "firmware/provider1", "SYSTEM"))
    }
    @Test fun updateOrUnavailableRuntimeInvalidatesRecord() {
        for (current in listOf(null, "", "firmware2/provider1", "firmware/provider2"))
            assertEquals(AuthenticationUiOwner.UNKNOWN, resolveRecordedFingerprintUiOwner(current, "firmware/provider1", "SYSTEM"))
    }
    @Test fun corruptOwnerRemainsUnknown() {
        assertEquals(AuthenticationUiOwner.UNKNOWN, resolveRecordedFingerprintUiOwner("a", "a", "invalid"))
    }
    @Test fun profileAppliesOnlyToFrameworkAndExplicitOverrideWins() {
        fun owner(framework: Boolean, override: AuthenticationUiOwner) = resolveAuthenticationUiOwner(
            if (framework) AuthenticationUiBackend.FRAMEWORK_FINGERPRINT else AuthenticationUiBackend.OTHER_LEGACY,
            missingSystemUi = false, placement = FingerprintSensorPlacement.SIDE,
            frameworkOverride = override, verifiedFrameworkOwner = AuthenticationUiOwner.SYSTEM).owner
        assertEquals(AuthenticationUiOwner.SYSTEM, owner(true, AuthenticationUiOwner.UNKNOWN))
        assertEquals(AuthenticationUiOwner.COMPAT, owner(true, AuthenticationUiOwner.COMPAT))
        assertEquals(AuthenticationUiOwner.UNKNOWN, owner(false, AuthenticationUiOwner.UNKNOWN))
    }

    @Test
    fun fullscreenContractDoesNotSuppressCompatInAnUnverifiedWindow() {
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.UNKNOWN,
            byWindow = mapOf(WindowMode.FULLSCREEN to AuthenticationUiOwner.SYSTEM)
        )
        assertEquals(AuthenticationUiOwner.SYSTEM, profile.ownerFor(WindowMode.FULLSCREEN))
        assertEquals(AuthenticationUiOwner.UNKNOWN, profile.ownerFor(WindowMode.MULTI_WINDOW))
        assertEquals(AuthenticationUiOwner.UNKNOWN, profile.ownerFor(WindowMode.APP_BUBBLE))
    }

    @Test
    fun scopedEvidenceOverridesTheOldAllWindowRecord() {
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.SYSTEM,
            byWindow = mapOf(
                WindowMode.APP_BUBBLE to AuthenticationUiOwner.COMPAT,
                WindowMode.MULTI_WINDOW to AuthenticationUiOwner.UNKNOWN
            )
        )
        assertEquals(AuthenticationUiOwner.SYSTEM, profile.ownerFor(WindowMode.FULLSCREEN))
        assertEquals(AuthenticationUiOwner.SYSTEM, profile.ownerFor(WindowMode.MULTI_WINDOW))
        assertEquals(AuthenticationUiOwner.COMPAT, profile.ownerFor(WindowMode.APP_BUBBLE))
    }

    @Test
    fun windowModeRequiresTheHostToDistinguishSplitFromBubble() {
        fun mode(
            multiWindow: Boolean,
            inBubbleTask: Boolean = false,
            declared: WindowMode? = null
        ) = resolveFrameworkFingerprintWindowMode(multiWindow, inBubbleTask, false, declared)

        assertEquals(HostMode.FULLSCREEN, mode(false))
        assertEquals(HostMode.AMBIGUOUS_MULTI_WINDOW, mode(true))
        assertEquals(HostMode.AMBIGUOUS_MULTI_WINDOW, mode(true, declared = WindowMode.FULLSCREEN))
        assertEquals(HostMode.MULTI_WINDOW, mode(true, declared = WindowMode.MULTI_WINDOW))
        assertEquals(HostMode.APP_BUBBLE, mode(true, declared = WindowMode.APP_BUBBLE))
        assertEquals(HostMode.APP_BUBBLE, mode(true, inBubbleTask = true, declared = WindowMode.MULTI_WINDOW))
    }

    @Test
    fun reparentedBubbleCannotBorrowAVerifiedSplitProfileWithoutHostEvidence() {
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.UNKNOWN,
            byWindow = mapOf(WindowMode.MULTI_WINDOW to AuthenticationUiOwner.SYSTEM)
        )
        val mode = resolveFrameworkFingerprintWindowMode(
            inMultiWindow = true,
            inBubbleTask = false,
            inPictureInPicture = false
        )
        assertEquals(AuthenticationUiOwner.UNKNOWN, profile.ownerFor(mode))
        val declaredSplitMode = resolveFrameworkFingerprintWindowMode(
            inMultiWindow = true,
            inBubbleTask = false,
            inPictureInPicture = false,
            declaredMode = WindowMode.MULTI_WINDOW
        )
        assertEquals(AuthenticationUiOwner.SYSTEM, profile.ownerFor(declaredSplitMode))
    }

    @Test
    fun knownBubbleUsesItsProfileEvenWithoutThePlatformMultiWindowFlag() {
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.UNKNOWN,
            byWindow = mapOf(
                WindowMode.FULLSCREEN to AuthenticationUiOwner.COMPAT,
                WindowMode.APP_BUBBLE to AuthenticationUiOwner.SYSTEM
            )
        )
        val mode = resolveFrameworkFingerprintWindowMode(
            inMultiWindow = false,
            inBubbleTask = true,
            inPictureInPicture = false
        )
        assertEquals(HostMode.APP_BUBBLE, mode)
        assertEquals(AuthenticationUiOwner.SYSTEM, profile.ownerFor(mode))
    }

    @Test
    fun ambiguousMultiWindowUsesTheOwnerVerifiedInBothModes() {
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.UNKNOWN,
            byWindow = mapOf(
                WindowMode.MULTI_WINDOW to AuthenticationUiOwner.SYSTEM,
                WindowMode.APP_BUBBLE to AuthenticationUiOwner.SYSTEM
            )
        )
        val mode = resolveFrameworkFingerprintWindowMode(
            inMultiWindow = true,
            inBubbleTask = false,
            inPictureInPicture = false
        )
        assertEquals(AuthenticationUiOwner.SYSTEM, profile.ownerFor(mode))
    }

    @Test
    fun conflictingModeRecordsKeepAnAmbiguousMultiWindowUnknown() {
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.SYSTEM,
            byWindow = mapOf(WindowMode.APP_BUBBLE to AuthenticationUiOwner.COMPAT)
        )
        val mode = resolveFrameworkFingerprintWindowMode(
            inMultiWindow = true,
            inBubbleTask = false,
            inPictureInPicture = false
        )
        assertEquals(AuthenticationUiOwner.UNKNOWN, profile.ownerFor(mode))
    }

    @Test
    fun pictureInPictureDoesNotBorrowAnotherMode() {
        val mode = resolveFrameworkFingerprintWindowMode(
            inMultiWindow = true,
            inBubbleTask = true,
            inPictureInPicture = true
        )
        val profile = VerifiedFrameworkFingerprintUiOwners(
            allWindows = AuthenticationUiOwner.UNKNOWN,
            byWindow = mapOf(
                WindowMode.MULTI_WINDOW to AuthenticationUiOwner.SYSTEM,
                WindowMode.APP_BUBBLE to AuthenticationUiOwner.SYSTEM
            )
        )
        assertEquals(AuthenticationUiOwner.UNKNOWN, profile.ownerFor(mode))
    }
}
