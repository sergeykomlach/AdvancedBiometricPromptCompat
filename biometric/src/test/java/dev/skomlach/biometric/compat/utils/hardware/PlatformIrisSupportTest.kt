package dev.skomlach.biometric.compat.utils.hardware

import androidx.biometric.BiometricManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformIrisSupportTest {
    @Test
    fun `generic weak label confirms Iris when the sensor is advertised and Face plus fingerprint cannot explain it`() {
        assertEquals(PlatformIrisSupport.SUPPORTED, resolve(BIOMETRICS) {
            error("WEAK already confirms the modality")
        })
    }

    @Test
    fun `generic labels remain ambiguous with Face and fingerprint or without an Iris sensor signal`() {
        assertEquals(
            PlatformIrisSupport.UNKNOWN,
            resolve(BIOMETRICS, hasFaceAndFingerprint = true) { BIOMETRICS }
        )
        assertEquals(
            PlatformIrisSupport.UNKNOWN,
            resolve(BIOMETRICS, hasIrisSensor = false) { BIOMETRICS }
        )
    }

    @Test
    fun `weak Face and fingerprint only labels exclude Iris even if its sensor exists`() {
        for (label in listOf(FACE, FINGERPRINT)) {
            assertEquals(PlatformIrisSupport.UNSUPPORTED, resolve(label) {
                error("WEAK already excludes Iris")
            })
        }
    }

    @Test
    fun `strong label can confirm Iris but excluding it at STRONG does not rule out WEAK`() {
        assertEquals(PlatformIrisSupport.SUPPORTED, resolve("Unknown weak label") { BIOMETRICS })
        assertEquals(PlatformIrisSupport.UNKNOWN, resolve("Unknown weak label") { FINGERPRINT })
    }

    @Test
    fun `explicit OEM Iris setting disambiguates devices that also have Face and fingerprint`() {
        assertEquals(PlatformIrisSupport.SUPPORTED, resolve(IRIS, hasFaceAndFingerprint = true) {
            error("WEAK explicitly names Iris")
        })
        assertEquals(PlatformIrisSupport.SUPPORTED, resolve("Unknown weak label", hasFaceAndFingerprint = true) {
            "Розпізнавання райдужки"
        })
        assertEquals(PlatformIrisSupport.UNKNOWN, resolve(IRIS, hasIrisSensor = false))
    }

    @Test
    fun `missing labels and temporary errors do not rule out Iris`() {
        assertEquals(
            PlatformIrisSupport.UNSUPPORTED,
            resolve(null, weakStatus = BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)
        )
        for (status in listOf(
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED
        )) {
            assertEquals(PlatformIrisSupport.UNKNOWN, resolve(null, weakStatus = status))
        }
        assertEquals(
            PlatformIrisSupport.UNKNOWN,
            resolvePlatformIrisSupport(BIOMETRICS, BIOMETRICS, FINGERPRINT, BIOMETRICS, true, false)
        )
    }

    @Test
    fun `a current Iris button and successful status are both needed to report enrollment`() {
        assertTrue(isIrisEnrollmentAdvertised(PlatformIrisSupport.SUPPORTED, BIOMETRICS, BIOMETRICS, true) {
            BiometricManager.BIOMETRIC_SUCCESS
        })
        assertFalse(isIrisEnrollmentAdvertised(PlatformIrisSupport.SUPPORTED, BIOMETRICS, BIOMETRICS, true) {
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        })
        assertFalse(isIrisEnrollmentAdvertised(PlatformIrisSupport.SUPPORTED, FINGERPRINT, BIOMETRICS, true) {
            BiometricManager.BIOMETRIC_SUCCESS
        })
        assertFalse(isIrisEnrollmentAdvertised(PlatformIrisSupport.UNKNOWN, BIOMETRICS, BIOMETRICS, true) {
            BiometricManager.BIOMETRIC_SUCCESS
        })
    }

    @Test
    fun `explicit Iris button can establish enrollment without a recognized OEM setting name`() {
        val unknown = PlatformIrisSupport.UNKNOWN
        assertTrue(isIrisEnrollmentAdvertised(unknown, IRIS, null, hasIrisSensor = true) {
            BiometricManager.BIOMETRIC_SUCCESS
        })
        assertFalse(isIrisEnrollmentAdvertised(unknown, IRIS, null, hasIrisSensor = true) {
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        })
        assertFalse(isIrisEnrollmentAdvertised(unknown, IRIS, null, hasIrisSensor = false) {
            error("An Iris sensor must be advertised")
        })
        assertFalse(isIrisEnrollmentAdvertised(unknown, "Use face or iris", null, hasIrisSensor = true) {
            error("A combined button cannot establish Iris enrollment")
        })
    }

    @Test
    fun `explicit Iris support alone cannot attribute an ambiguous biometric button to Iris`() {
        assertFalse(isIrisEnrollmentAdvertised(
            PlatformIrisSupport.SUPPORTED, BIOMETRICS, null, hasIrisSensor = true
        ) { error("A generic label requires Iris evidence at this strength") })
    }

    @Test
    fun `legacy Samsung exception applies when app support is unknown`() {
        assertTrue(isPlatformIrisHardwareAvailable(
            PlatformIrisSupport.UNKNOWN, supportsAppBiometricStrings = false,
            hasLegacyPlatformIrisEvidence = { false },
            hasLegacySamsungFaceAndIris = { true }
        ))
        assertFalse(isPlatformIrisHardwareAvailable(
            PlatformIrisSupport.UNSUPPORTED, supportsAppBiometricStrings = true,
            hasLegacyPlatformIrisEvidence = { true },
            hasLegacySamsungFaceAndIris = { true }
        ))
    }

    @Test
    fun `modern Iris does not depend on marketing metadata or hardware features alone`() {
        assertTrue(isPlatformIrisHardwareAvailable(
            PlatformIrisSupport.SUPPORTED, supportsAppBiometricStrings = true,
            hasLegacyPlatformIrisEvidence = { error("Confirmed by Android") },
            hasLegacySamsungFaceAndIris = { error("Confirmed by Android") }
        ))
        assertFalse(isPlatformIrisHardwareAvailable(
            PlatformIrisSupport.UNKNOWN, supportsAppBiometricStrings = true,
            hasLegacyPlatformIrisEvidence = { true },
            hasLegacySamsungFaceAndIris = { false }
        ))
    }

    private fun resolve(
        settingName: String?,
        hasIrisSensor: Boolean = true,
        hasFaceAndFingerprint: Boolean = false,
        weakStatus: Int? = null,
        strongSettingName: () -> String? = { null }
    ): PlatformIrisSupport = resolvePlatformIrisSupport(
        settingName, FACE, FINGERPRINT, BIOMETRICS, hasIrisSensor, hasFaceAndFingerprint,
        strongSettingName = strongSettingName,
        weakAuthStatus = { weakStatus }
    )

    private companion object {
        const val FACE = "Use face"
        const val FINGERPRINT = "Use fingerprint"
        const val BIOMETRICS = "Use biometrics"
        const val IRIS = "Use iris"
    }
}
