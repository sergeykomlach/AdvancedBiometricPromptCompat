package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class FaceNativeQualityTest {
    @Test
    fun diagnosticAveragesKeepBlurredAndSharpFramesSeparateAndClearBetweenCaptures() {
        val stats = FaceQualityStats()
        assertNull(stats.finish())
        val native = FaceNativeQuality(121, 32, 12, 18, 1)
        stats.add(native, 240, 1000, blurry = true)
        stats.add(native, 260, 900, blurry = true)
        stats.add(native, 350, 1500, blurry = false)
        val summary = checkNotNull(stats.finish())
        assertTrue(summary.contains("clear=n=1 [350, 1500, 121, 32, 12, 18, 1]"))
        assertTrue(summary.contains("blur=n=2 [250, 950, 121, 32, 12, 18, 1]"))
        assertNull(stats.finish())
    }

    @Test
    fun rotatedBoxesSampleTheSameNativePixelsWithoutPaddingOrBackground() {
        val plane = ByteArray(7 * 16 + 12)
        for (row in 1..4) plane.fill(201.toByte(), row * 16 + 2, row * 16 + 7)
        val boxes = listOf(Rect(2, 1, 7, 5), Rect(3, 2, 7, 7), Rect(5, 3, 10, 7), Rect(1, 5, 5, 10))
        boxes.forEachIndexed { turn, box ->
            assertEquals(FaceNativeQuality(201, 0, 0, 0, 0), measureFaceDetail(plane, 16, 12, 8, turn * 90, box))
        }
    }

    @Test
    fun incompletePlanesAndInvalidGeometryHaveNoMeasurement() {
        val face = Rect(0, 0, 8, 6)
        val plane = ByteArray(48)
        assertNull(measureFaceDetail(plane, 7, 8, 6, 0, face))
        assertNull(measureFaceDetail(plane, 9, 8, 6, 0, face))
        assertNull(measureFaceDetail(plane, Int.MAX_VALUE, 8, 6, 0, face))
        assertNull(measureFaceDetail(plane, 8, 8, 6, 45, face))
        assertNull(measureFaceDetail(plane, 8, 8, 6, 90, face))
        assertNull(measureFaceDetail(plane, 8, 8, 6, 0, Rect(0, 0, 2, 6)))
    }

    @Test
    fun sharpEdgesLoseDetailWithMotionDefocusAndLowContrast() {
        fun detail(radiusX: Int, radiusY: Int, amplitude: Int = 80): FaceNativeQuality {
            val plane = ByteArray(256 * 256) { i ->
                var sum = 0
                for (dy in -radiusY..radiusY) for (dx in -radiusX..radiusX) {
                    sum += ((i % 256 + dx + 7) / 7 % 2 + (i / 256 + dy + 11) / 11 % 2) * amplitude
                }
                (32 + sum / ((2 * radiusX + 1) * (2 * radiusY + 1))).toByte()
            }
            return checkNotNull(measureFaceDetail(plane, 256, 256, 256, 0, Rect(0, 0, 256, 256)))
        }
        val sharp = detail(0, 0)
        for (soft in listOf(detail(3, 0), detail(2, 2), detail(0, 0, 20))) {
            assertTrue(soft.contrast < sharp.contrast)
            assertTrue(soft.laplacian < sharp.laplacian)
            assertTrue(soft.tenengrad < sharp.tenengrad)
        }
        assertEquals(0, sharp.noise)
    }

    @Test
    fun alternatingNoiseIncreasesLaplacianWithoutCoherentEdges() {
        val pixels = ByteArray(512 * 512) { if ((it + it / 512) % 2 == 0) 0 else -1 }
        val result = checkNotNull(measureFaceDetail(pixels, 512, 512, 512, 0, Rect(0, 0, 512, 512)))
        assertEquals(1020, result.laplacian)
        assertEquals(0, result.tenengrad)
        assertTrue(result.noise > 0)
    }
}
