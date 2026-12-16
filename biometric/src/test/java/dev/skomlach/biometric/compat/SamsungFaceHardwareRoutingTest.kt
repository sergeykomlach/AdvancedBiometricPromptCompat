package dev.skomlach.biometric.compat

import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import dev.skomlach.biometric.compat.utils.hardware.BiometricPromptHardware
import dev.skomlach.biometric.compat.utils.hardware.PlatformFaceSupport
import dev.skomlach.biometric.compat.utils.hardware.isPlatformFaceHardwareAvailable
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class VendorFaceHardwareRoutingTest {
    private fun reportsFace(name: String, official: Boolean = false): Boolean {
        val context = RuntimeEnvironment.getApplication()
        val pm = shadowOf(context.packageManager)
        pm.clearSystemAvailableFeatures()
        pm.setSystemFeature(PackageManager.FEATURE_FACE, official)
        pm.addSystemAvailableFeature(FeatureInfo().apply { this.name = name })
        return BiometricPromptHardware.BiometricModalityDetector.detect(
            context, BiometricType.BIOMETRIC_FACE
        ).hardwarePresent
    }

    @Test
    fun cameraFeaturesAndSubstringsDoNotAdvertiseFaceAuthentication() {
        for (name in listOf("vendor.hardware.interface", "vendor.hardware.surface",
            "vendor.hardware.camera.face_detection", "vendor.camera.face_recognition",
            "vendor.face_recognition.camera", "vendor.front_camera.face_recognition",
            "vendor.camera2.face_recognition", "vendor.hardware.front-camera.face.support",
            "vendor.hardware.camera.face", "vendor.hardware.facebeauty", "vendor.auth.interface")) {
            assertFalse(name, reportsFace(name))
        }
    }

    @Test
    fun officialAndExplicitVendorAuthenticationFeaturesStillCount() {
        assertTrue(reportsFace("vendor.hardware.interface", official = true))
        for (name in listOf("vendor.hardware.face", "vendor.hardware.biometrics.face",
            "vendor.feature.FaceUnlock", "vendor.face_authentication", "vendor.face.recognition",
            "oppo.hardware.face.support", "oppo.hardware.face.3d.support", "oplus.hardware.face.support",
            "com.samsung.android.bio.face")) {
            assertTrue(name, reportsFace(name))
        }
    }
}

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
