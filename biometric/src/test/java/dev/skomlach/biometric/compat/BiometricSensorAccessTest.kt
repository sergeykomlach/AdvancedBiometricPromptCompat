package dev.skomlach.biometric.compat

import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import dev.skomlach.biometric.compat.utils.SensorAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricSensorAccessTest {
    @Test fun directCameraOnlyResolvesCamera2Absence() {
        var attached = true
        val provider = object : DirectCameraProvider {
            override fun hasDirectCamera() = attached
        }
        for (status in SensorAccess.entries) {
            val expected = if (status == SensorAccess.UNAVAILABLE) SensorAccess.NO_BLOCK_REPORTED else status
            assertEquals(expected, status.forCamera { provider })
            assertEquals(status, status.forCamera { null })
        }
        attached = false
        assertEquals(SensorAccess.UNAVAILABLE, SensorAccess.UNAVAILABLE.forCamera { provider })
    }

    private val face = SelectedBiometricRoute(
        BiometricType.BIOMETRIC_FACE, BiometricProviderType.SOFTWARE, false, listOf(CAMERA)
    )
    private val voice = SelectedBiometricRoute(
        BiometricType.BIOMETRIC_VOICE, BiometricProviderType.SOFTWARE, false, listOf(RECORD_AUDIO)
    )

    @Test fun firstGrantAndForegroundAreRequiredOnlyAtCapture() {
        for (stage in SensorCheckStage.entries) {
            val pass = BiometricSensorAccess(stage, { SensorAccess.PERMISSION_REQUIRED },
                { SensorAccess.FOREGROUND_REQUIRED })
            assertFalse(pass.requiresResumedHost)
            val camera = pass.denial(face)
            val microphone = pass.denial(voice)
            if (stage == SensorCheckStage.CAPTURE) {
                assertEquals(CAMERA, camera?.permission)
                assertEquals(SensorAccess.PERMISSION_REQUIRED, camera?.access)
                assertEquals(RECORD_AUDIO, microphone?.permission)
                assertEquals(SensorAccess.FOREGROUND_REQUIRED, microphone?.access)
                assertTrue(pass.requiresResumedHost)
            } else {
                assertNull(camera)
                assertNull(microphone)
                assertFalse(pass.requiresResumedHost)
            }
        }
    }

    @Test fun eachPassReadsOnlyItsOwnSensorsAndObservesRecovery() {
        var access = SensorAccess.NO_BLOCK_REPORTED
        var checks = 0
        fun pass() = BiometricSensorAccess(SensorCheckStage.CAPTURE, { ++checks; access },
            { error("Unexpected microphone probe") })
        val first = pass()
        assertNull(first.denial(face.copy(usesBiometricPromptHardware = true)))
        assertNull(first.denial(voice.copy(permissions = emptyList())))
        assertFalse(first.requiresResumedHost)
        assertNull(first.denial(face))
        assertTrue(first.requiresResumedHost)
        access = SensorAccess.DISABLED
        assertNull(first.denial(face))
        assertEquals(SensorAccess.DISABLED, pass().denial(face)?.access)
        access = SensorAccess.UNKNOWN
        assertNull(pass().denial(face))
        assertEquals(3, checks)
    }

    @Test fun absentCameraAndMutedMicrophoneKeepTheirOwnReasonsAtEveryStage() {
        for (stage in SensorCheckStage.entries) {
            val pass = BiometricSensorAccess(stage, { SensorAccess.UNAVAILABLE }, { SensorAccess.MUTED })
            assertEquals(SensorAccess.UNAVAILABLE, pass.denial(face)?.access)
            assertEquals(SensorAccess.MUTED, pass.denial(voice)?.access)
        }
    }
}
