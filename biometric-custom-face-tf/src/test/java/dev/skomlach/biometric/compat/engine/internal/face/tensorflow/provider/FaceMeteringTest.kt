package dev.skomlach.biometric.compat.engine.internal.face.tensorflow.provider

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FaceMeteringTest {
    @Test
    fun rotationsRecoverTheSameOffCenterFaceWithoutMirroring() {
        val sensorFace = Rect(60, 120, 300, 300)
        val upright = listOf(
            Rect(60, 120, 300, 300),
            Rect(420, 60, 600, 300),
            Rect(660, 420, 900, 600),
            Rect(120, 660, 300, 900)
        )
        for ((quarterTurns, face) in upright.withIndex()) {
            assertEquals(sensorFace, nativeFaceBounds(face, 960, 720, quarterTurns * 90))
        }
    }

    @Test
    fun bothFourByThreeStreamsMeterTheSameAreaOnASlightlyWiderSensor() {
        // Both streams use the central 4160 pixels, leaving 24 pixels at each side.
        val sensor = Rect(0, 0, 4208, 3120)
        val expected = Rect(457, 650, 1151, 1170)
        assertEquals(expected, faceMeteringRect(Rect(120, 660, 300, 900), 960, 720, 270, sensor))
        assertEquals(expected, faceMeteringRect(Rect(180, 990, 450, 1350), 1440, 1080, 270, sensor))
    }

    @Test
    fun widescreenStreamUsesVisibleCenterOfOffsetCropEvenAtFrameEdge() {
        // The 16:9 stream covers sensor x=100..3300 and y=350..2150.
        val crop = Rect(100, 50, 3300, 2450)
        val face = Rect(1040, 540, 1280, 720)
        assertEquals(Rect(2800, 1775, 3200, 2075), faceMeteringRect(face, 1280, 720, 0, crop))
        assertEquals(Rect(1040, 540, 1280, 720), face)
        assertEquals(Rect(100, 50, 3300, 2450), crop)
    }

    @Test
    fun invalidBoxesAndGeometryNeverProduceMeteringRequests() {
        val crop = Rect(0, 0, 4000, 3000)
        val face = Rect(10, 10, 300, 400)
        for (invalid in listOf(Rect(), Rect(-1, 0, 200, 200), Rect(400, 0, 721, 200),
            Rect(0, 700, 200, 961), Rect(0, Int.MIN_VALUE, 200, 100))) {
            assertNull(faceMeteringRect(invalid, 960, 720, 270, crop))
        }
        assertNull(faceMeteringRect(face, 960, 720, 45, crop))
        assertNull(faceMeteringRect(face, 0, 720, 0, crop))
        assertNull(faceMeteringRect(face, 960, 720, 0, Rect()))
        assertNull(faceMeteringRect(face, 960, 720, 0, Rect(-1, 0, 100, 100)))
    }
}
