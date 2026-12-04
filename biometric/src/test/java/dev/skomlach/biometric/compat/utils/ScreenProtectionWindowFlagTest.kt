package dev.skomlach.biometric.compat.utils

import dev.skomlach.biometric.compat.utils.WindowProtectionState.OptionalPolicy.HIDE_OVERLAYS
import dev.skomlach.biometric.compat.utils.WindowProtectionState.OptionalPolicy.RECENTS_SCREENSHOTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ScreenProtectionWindowFlagTest {
    @Test
    fun legacyCallsHideOverlaysAndOnlyOptInToHostRecentsProtection() {
        for (includeHost in listOf(false, true)) {
            val ownership = WindowProtectionState()
            val policies = ScreenProtection.WindowPolicies.legacy(includeHost)
            val overlayWrites = mutableListOf<Boolean>()
            val recentsWrites = mutableListOf<Boolean>()

            ownership.updateOptionalPolicy(HIDE_OVERLAYS, true, policies.overlayWindowsHidden, overlayWrites::add)
            ownership.updateOptionalPolicy(RECENTS_SCREENSHOTS, true, policies.recentsScreenshotEnabled, recentsWrites::add)
            ownership.updateOptionalPolicy(HIDE_OVERLAYS, false, null, overlayWrites::add)
            ownership.updateOptionalPolicy(RECENTS_SCREENSHOTS, false, null, recentsWrites::add)

            assertEquals(listOf(true, false), overlayWrites)
            assertEquals(if (includeHost) listOf(false, true) else emptyList(), recentsWrites)
            assertFalse(ownership.hasChanges)
        }
    }

    @Test
    fun releasingWindowWithPreexistingHostProtectionLeavesItSecure() {
        val ownership = WindowProtectionState()
        var secure = true
        ownership.update(protect = true, isSecure = secure) { secure = it }
        ownership.update(protect = false, isSecure = secure) { secure = it }
        assertTrue(secure)
    }

    @Test
    fun repeatedAcquisitionStillReleasesLibraryProtection() {
        val ownership = WindowProtectionState()
        var secure = false
        ownership.update(protect = true, isSecure = secure) { secure = it }
        assertTrue(secure)
        ownership.update(protect = true, isSecure = secure) { secure = it }
        ownership.update(protect = false, isSecure = secure) { secure = it }
        assertFalse(secure)

        secure = true
        ownership.update(protect = false, isSecure = secure) { secure = it }
        assertTrue(secure)
    }

    @Test
    fun failedReleaseKeepsOwnershipForRetry() {
        val ownership = WindowProtectionState()
        var secure = false
        ownership.update(protect = true, isSecure = secure) { secure = it }
        try {
            ownership.update(protect = false, isSecure = secure) { throw IllegalStateException() }
            fail("Expected release error")
        } catch (_: IllegalStateException) {
            assertTrue(secure)
        }
        ownership.update(protect = false, isSecure = secure) { secure = it }
        assertFalse(secure)
    }

    @Test
    fun releaseRestoresBothOptionalPoliciesChangedByTheLibrary() {
        val ownership = WindowProtectionState()
        var overlaysHidden = false
        var recentsEnabled = true
        val setOverlays: (Boolean) -> Boolean = { overlaysHidden = it; true }
        val setRecents: (Boolean) -> Boolean = { recentsEnabled = it; true }

        ownership.updateOptionalPolicy(HIDE_OVERLAYS, true, overlaysHidden, setOverlays)
        ownership.updateOptionalPolicy(RECENTS_SCREENSHOTS, true, recentsEnabled, setRecents)
        assertTrue(overlaysHidden)
        assertFalse(recentsEnabled)
        ownership.updateOptionalPolicy(HIDE_OVERLAYS, false, null, setOverlays)
        ownership.updateOptionalPolicy(RECENTS_SCREENSHOTS, false, null, setRecents)
        assertFalse(overlaysHidden)
        assertTrue(recentsEnabled)
        assertFalse(ownership.hasChanges)
    }

    @Test
    fun unknownOrAlreadyRestrictedOptionalPoliciesAreLeftToTheirOwner() {
        for ((policy, protectedValue) in listOf(HIDE_OVERLAYS to true, RECENTS_SCREENSHOTS to false)) {
            for (currentValue in listOf(null, protectedValue)) {
                val ownership = WindowProtectionState()
                val writes = mutableListOf<Boolean>()
                ownership.updateOptionalPolicy(policy, true, currentValue, writes::add)
                ownership.updateOptionalPolicy(policy, false, null, writes::add)
                assertTrue(writes.isEmpty())
                assertFalse(ownership.hasChanges)
            }
        }
    }

    @Test
    fun failedOptionalRestorationRemainsOwnedAndCanBeRetried() {
        val ownership = WindowProtectionState()
        val writes = mutableListOf<Boolean>()
        ownership.updateOptionalPolicy(HIDE_OVERLAYS, true, false, writes::add)
        ownership.updateOptionalPolicy(HIDE_OVERLAYS, true, false, writes::add)
        ownership.updateOptionalPolicy(HIDE_OVERLAYS, false, null) { false }
        assertTrue(ownership.hasChanges)
        ownership.updateOptionalPolicy(HIDE_OVERLAYS, false, null, writes::add)
        assertFalse(ownership.hasChanges)
        assertEquals(listOf(true, false), writes)
    }
}
