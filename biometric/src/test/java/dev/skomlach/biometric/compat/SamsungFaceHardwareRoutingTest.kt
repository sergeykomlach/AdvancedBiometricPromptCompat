package dev.skomlach.biometric.compat

import dev.skomlach.biometric.compat.utils.hardware.PlatformFaceSupport
import dev.skomlach.biometric.compat.utils.hardware.isPlatformFaceHardwareAvailable
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungFaceHardwareRoutingTest {

    @Test
    fun `samsung model codes are recognized as samsung devices`() {
        assertTrue(isSamsungDeviceModel("SM-S928B"))
        assertTrue(isSamsungDeviceModel("Galaxy S24 Ultra"))
        assertTrue(isSamsungDeviceModel("Samsung Galaxy S24 Ultra"))
        assertFalse(isSamsungDeviceModel("Pixel 8 Pro"))
    }

    @Test
    fun `confirmed app face is available without legacy or model evidence`() {
        assertTrue(
            isPlatformFaceHardwareAvailable(
                PlatformFaceSupport.SUPPORTED, supportsAppBiometricStrings = true,
                hasLegacyPlatformFaceEvidence = { error("Unexpected legacy probe") },
                hasLegacySamsungFaceAndIris = { error("Unexpected model probe") }
            )
        )
    }

    @Test
    fun `framework exclusion overrides legacy Samsung evidence`() {
        assertFalse(
            isPlatformFaceHardwareAvailable(
                PlatformFaceSupport.UNSUPPORTED, supportsAppBiometricStrings = true,
                hasLegacyPlatformFaceEvidence = { true },
                hasLegacySamsungFaceAndIris = { true }
            )
        )
    }

    @Test
    fun `unknown app face uses legacy feature evidence only before Android twelve`() {
        assertTrue(
            isPlatformFaceHardwareAvailable(
                PlatformFaceSupport.UNKNOWN, supportsAppBiometricStrings = false,
                hasLegacyPlatformFaceEvidence = { true },
                hasLegacySamsungFaceAndIris = { false }
            )
        )
        assertFalse(
            isPlatformFaceHardwareAvailable(
                PlatformFaceSupport.UNKNOWN, supportsAppBiometricStrings = true,
                hasLegacyPlatformFaceEvidence = { true },
                hasLegacySamsungFaceAndIris = { false }
            )
        )
    }

    @Test
    fun `known legacy Samsung face and iris remain available without class evidence`() {
        assertTrue(
            isPlatformFaceHardwareAvailable(
                PlatformFaceSupport.UNKNOWN, supportsAppBiometricStrings = false,
                hasLegacyPlatformFaceEvidence = { false },
                hasLegacySamsungFaceAndIris = { true }
            )
        )
    }
}
