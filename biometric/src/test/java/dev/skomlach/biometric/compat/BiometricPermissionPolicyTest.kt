package dev.skomlach.biometric.compat

import android.Manifest
import dev.skomlach.biometric.compat.utils.SensorAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricPermissionPolicyTest {

    @Test
    fun setupStopsAfterPermissionDeniedWhenNoRouteRemains() {
        assertTrue(
            shouldStopAfterPermissionDenied(
                enroll = true,
                deniedPermissions = listOf(Manifest.permission.RECORD_AUDIO),
                hasUsableRouteAfterDeniedModules = false
            )
        )
    }

    @Test
    fun setupContinuesAfterPermissionDeniedWhenAnotherRouteRemains() {
        assertFalse(
            shouldStopAfterPermissionDenied(
                enroll = true,
                deniedPermissions = listOf(Manifest.permission.RECORD_AUDIO),
                hasUsableRouteAfterDeniedModules = true
            )
        )
    }

    @Test
    fun authenticationDoesNotStopAfterPermissionDeniedPolicy() {
        assertFalse(
            shouldStopAfterPermissionDenied(
                enroll = false,
                deniedPermissions = listOf(Manifest.permission.RECORD_AUDIO)
            )
        )
    }

    @Test
    fun setupDoesNotStopWhenNoPermissionWasDenied() {
        assertFalse(
            shouldStopAfterPermissionDenied(
                enroll = true,
                deniedPermissions = emptyList()
            )
        )
    }

    @Test
    fun permissionDeniedRoutePolicyTreatsSystemRouteAsUsableWithoutLegacyFallback() {
        val systemRoute = SelectedBiometricRoute(
            type = BiometricType.BIOMETRIC_FINGERPRINT,
            provider = BiometricProviderType.HARDWARE,
            usesBiometricPromptHardware = true,
            permissions = listOf(Manifest.permission.USE_BIOMETRIC)
        )

        assertTrue(hasUsableBiometricRoute(listOf(systemRoute)))
        assertFalse(hasPendingLegacyBiometricRoute(listOf(systemRoute)))
    }

    @Test
    fun permissionDeniedRoutePolicyKeepsIndependentLegacyFallback() {
        val legacyRoute = SelectedBiometricRoute(
            type = BiometricType.BIOMETRIC_FINGERPRINT,
            provider = BiometricProviderType.SOFTWARE,
            usesBiometricPromptHardware = false,
            permissions = listOf(Manifest.permission.RECORD_AUDIO)
        )

        assertTrue(hasUsableBiometricRoute(listOf(legacyRoute)))
        assertTrue(hasPendingLegacyBiometricRoute(listOf(legacyRoute)))
    }

    @Test
    fun permissionDeniedRoutePolicyRejectsEmptyRoutes() {
        assertFalse(hasUsableBiometricRoute(emptyList()))
        assertFalse(hasPendingLegacyBiometricRoute(emptyList()))
    }

    private val face = SelectedBiometricRoute(
        BiometricType.BIOMETRIC_FACE, BiometricProviderType.SOFTWARE, false, listOf(Manifest.permission.CAMERA)
    )
    private val voice = SelectedBiometricRoute(
        BiometricType.BIOMETRIC_VOICE, BiometricProviderType.SOFTWARE, false, listOf(Manifest.permission.RECORD_AUDIO)
    )
    private val fingerprint = SelectedBiometricRoute(
        BiometricType.BIOMETRIC_FINGERPRINT, BiometricProviderType.HARDWARE, true,
        listOf(Manifest.permission.USE_BIOMETRIC)
    )

    @Test
    fun checksOnlySensorsUsedBySoftwareRoutes() {
        val sensors = BiometricSensorAccess(readCamera = { error("camera queried") },
            readMicrophone = { error("microphone queried") })
        assertEquals(null, sensors.blockedPermission(fingerprint))
        assertEquals(null, sensors.blockedPermission(face.copy(provider = BiometricProviderType.HARDWARE)))
        assertEquals(null, sensors.blockedPermission(voice.copy(permissions = emptyList())))
    }

    @Test
    fun blockedSensorsExcludeOnlyDependentSoftwareRoutes() {
        val routes = listOf(face, voice, fingerprint)
        fun remaining(camera: Boolean, mic: Boolean): List<SelectedBiometricRoute> {
            val sensors = BiometricSensorAccess(
                readCamera = { if (camera) SensorAccess.DISABLED else SensorAccess.NO_BLOCK_REPORTED },
                readMicrophone = { if (mic) SensorAccess.MUTED else SensorAccess.NO_BLOCK_REPORTED }
            )
            return routes.filter { sensors.blockedPermission(it) == null }
        }
        assertEquals(listOf(voice, fingerprint), remaining(camera = true, mic = false))
        assertEquals(listOf(face, fingerprint), remaining(camera = false, mic = true))
        assertEquals(listOf(fingerprint), remaining(camera = true, mic = true))
        assertEquals(routes, remaining(camera = false, mic = false))
    }

    @Test
    fun eachPassChecksARequiredSensorOnceAndReportsTheMatchingPermission() {
        var cameraChecks = 0
        var microphoneChecks = 0
        val sensors = BiometricSensorAccess(
            readCamera = { ++cameraChecks; SensorAccess.DISABLED },
            readMicrophone = { ++microphoneChecks; SensorAccess.MUTED }
        )
        repeat(2) {
            assertEquals(Manifest.permission.CAMERA, sensors.blockedPermission(face))
            assertEquals(Manifest.permission.RECORD_AUDIO, sensors.blockedPermission(voice))
        }
        assertEquals(1, cameraChecks)
        assertEquals(1, microphoneChecks)
    }
}
