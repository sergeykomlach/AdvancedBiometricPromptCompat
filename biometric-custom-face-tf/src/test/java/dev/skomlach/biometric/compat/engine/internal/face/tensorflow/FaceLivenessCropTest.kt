package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Rect
import android.graphics.Matrix
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class FaceLivenessCropTest {
    @Test
    fun defaultCropPreservesTheShapeOfAFrontalFace() {
        val crop = faceLivenessCropBounds(
            Rect(270, 300, 450, 540),
            720,
            1280,
            TensorFlowFaceConfig().livenessCropScale
        )
        assertEquals(Rect(240, 300, 480, 540), crop)
    }

    @Test
    fun cropsNearEitherFrameEdgeStaySquareAndContainTheFace() {
        assertEquals(
            Rect(0, 10, 240, 250),
            faceLivenessCropBounds(Rect(5, 10, 185, 250), 720, 1280, 1f)
        )
        assertEquals(
            Rect(480, 1030, 720, 1270),
            faceLivenessCropBounds(Rect(535, 1030, 715, 1270), 720, 1280, 1f)
        )
    }

    @Test
    fun explicitMarginIsUniformAndStaysInsideTheFrame() {
        assertEquals(
            Rect(0, 800, 480, 1280),
            faceLivenessCropBounds(Rect(15, 1020, 195, 1260), 720, 1280, 2f)
        )
    }

    @Test
    fun clippedOrUnusableFacesDoNotProduceLivenessInput() {
        assertNull(faceLivenessCropBounds(Rect(-1, 300, 179, 540), 720, 1280, 1f))
        assertNull(faceLivenessCropBounds(Rect(100, 300, 280, 1030), 720, 1280, 1f))
        assertNull(faceLivenessCropBounds(Rect(100, 300, 280, 540), 720, 1280, Float.NaN))
    }

    @Test
    fun counterclockwiseEyeLineBecomesHorizontalWithoutStretching() {
        val transform = checkNotNull(faceLivenessRollTransform(Rect(240, 300, 480, 540), 720, 1280, 30f))
        val eyes = floatArrayOf(308.03848f, 450f, 411.96152f, 390f)
        transform.mapPoints(eyes)
        assertArrayEquals(floatArrayOf(64f, 128f, 192f, 128f), eyes, 0.01f)
    }

    @Test
    fun rotatedQualityCropShiftsInwardWithoutPaddingAtEitherEdge() {
        for (crop in listOf(Rect(0, 0, 240, 240), Rect(480, 1040, 720, 1280))) {
            val transform = checkNotNull(faceLivenessRollTransform(crop, 720, 1280, 15f))
            val inverse = Matrix()
            assertTrue(transform.invert(inverse))
            val corners = floatArrayOf(0f, 0f, 256f, 0f, 256f, 256f, 0f, 256f)
            inverse.mapPoints(corners)
            for (index in corners.indices step 2) {
                assertTrue(corners[index] in -0.001f..720.001f)
                assertTrue(corners[index + 1] in -0.001f..1280.001f)
            }
            val center = floatArrayOf(crop.exactCenterX(), crop.exactCenterY())
            transform.mapPoints(center)
            assertTrue(center.all { it in 0f..256f })
        }
    }

    @Test
    fun rotatedQualityCropTooLargeToFitStillFails() {
        assertNull(faceLivenessRollTransform(Rect(0, 280, 720, 1000), 720, 1280, 15f))
    }
}
