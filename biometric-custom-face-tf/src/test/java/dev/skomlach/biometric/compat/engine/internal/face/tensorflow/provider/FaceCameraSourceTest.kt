package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.hardware.camera2.CameraCharacteristics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceCameraSourceTest {
    @Test
    fun realFrontCameraWinsAndExternalOnlyStaysCompatibilityCapture() {
        val external = checkNotNull(FaceCameraSource.from(
            "usb", CameraCharacteristics.LENS_FACING_EXTERNAL, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL
        ))
        val front = checkNotNull(FaceCameraSource.from(
            "front", CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL
        ))

        assertEquals(front, FaceCameraSource.preferred(listOf(external, front)))
        assertTrue(front.trusted)
        assertFalse(checkNotNull(FaceCameraSource.preferred(listOf(external))).trusted)
    }

    @Test
    fun pinnedSourceRejectsCameraReplacementAndChangedLensFacing() {
        val selection = checkNotNull(FaceCameraSource.from(
            "front", CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL
        ))
        assertTrue(selection.matches(
            "front", CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL
        ))
        assertFalse(selection.matches(
            "other", CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL
        ))
        assertFalse(selection.matches("front", CameraCharacteristics.LENS_FACING_FRONT, null))
        assertFalse(checkNotNull(FaceCameraSource.from("front", CameraCharacteristics.LENS_FACING_FRONT, null)).trusted)
        assertFalse(selection.matches("front", CameraCharacteristics.LENS_FACING_EXTERNAL, null))
        assertFalse(selection.matches(
            "front", CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL
        ))
        assertFalse(selection.matches("front", null, null))
        assertNull(FaceCameraSource.from("back", CameraCharacteristics.LENS_FACING_BACK, null))
    }
}
