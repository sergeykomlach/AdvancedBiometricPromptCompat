package dev.skomlach.biometric.compat.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckBiometricUIPolicyTest {
    @Test fun validatedPromptLayoutConfirmsUiResources() {
        assertEquals(BiometricUiAvailability.AVAILABLE, resolveBiometricUiAvailability(true, true))
    }

    @Test fun disabledProviderWinsOverCachedResources() {
        assertEquals(BiometricUiAvailability.UNAVAILABLE, resolveBiometricUiAvailability(false, true))
    }

    @Test fun unreadableOrUnrecognizedXmlDoesNotMeanMissingUi() {
        assertEquals(BiometricUiAvailability.UNKNOWN, resolveBiometricUiAvailability(true, false))
    }

    @Test fun hasExistsStaysTrueUntilSystemUiIsConfirmedUnavailable() {
        assertTrue(resolveBiometricUiAvailability(true, true).possiblyAvailable)
        assertTrue(resolveBiometricUiAvailability(true, false).possiblyAvailable)
        assertTrue(resolveBiometricUiAvailability(null, false).possiblyAvailable)
        assertFalse(resolveBiometricUiAvailability(false, true).possiblyAvailable)
    }

    @Test fun providerStateConfirmsUnavailabilityOnlyWhenDisabled() {
        fun status(enabled: Boolean?) = CheckBiometricUI.Provider("system-ui", enabled, null).availabilityWithoutPromptLayout

        assertTrue(status(false).confirmedUnavailable)
        assertFalse(status(true).confirmedUnavailable)
        assertFalse(status(null).confirmedUnavailable)
    }

    @Test fun packageVisibilityFailureDoesNotMeanMissingUi() {
        assertEquals(BiometricUiAvailability.UNKNOWN, resolveBiometricUiAvailability(null, false))
        assertEquals(BiometricUiAvailability.AVAILABLE, resolveBiometricUiAvailability(null, true))
    }
}
