package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class FaceLivenessCropTest {
    @Test
    fun darkBlurredAndDetailedFramesStayDistinctWithTheSameScratchBuffer() {
        val evaluator = FaceQualityEvaluator()
        val crop = Bitmap.createBitmap(252, 256, Bitmap.Config.ARGB_8888)
        try {
            crop.eraseColor(Color.BLACK)
            assertNull(evaluator.sharpness(crop, 52))
            crop.eraseColor(Color.WHITE)
            assertEquals(0, evaluator.sharpness(crop, 52))
            val pixels = IntArray(crop.width * crop.height) { if (it % 2 == 0) Color.WHITE else Color.GRAY }
            crop.setPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
            assertEquals(250 * 254, evaluator.sharpness(crop, 52))
        } finally {
            crop.recycle()
        }
    }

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
        assertNull(faceLivenessCropBounds(Rect(100, 300, 280, 1281), 720, 1280, 1f))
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

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun visibleFaceKeepsItsFullQualityRegionWhenOnlyTheRotationWouldClip() {
        // A 680 px square fits in 720 px, but at five degrees its corners span 737 px.
        for (portrait in listOf(true, false)) {
            val width = if (portrait) 720 else 1280
            val height = if (portrait) 1280 else 720
            val face = if (portrait) Rect(100, 300, 620, 980) else Rect(300, 100, 980, 620)
            val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val region = Rect(width / 2 - 340, height / 2 - 340, width / 2 + 340, height / 2 + 340)
                val canvas = Canvas(frame)
                val paint = Paint().apply { color = Color.GREEN }
                canvas.drawRect(region, paint)
                region.inset(16, 16)
                paint.color = Color.BLUE
                canvas.drawRect(region, paint)
                for (roll in listOf(-5f, 5f)) {
                    val crop = checkNotNull(createFaceLivenessCrop(frame, face, 1f, roll))
                    try {
                        assertEquals(256, crop.width)
                        assertEquals(256, crop.height)
                        for (x in listOf(0, 255)) {
                            for (y in listOf(0, 255)) {
                                assertEquals(Color.GREEN, crop.getPixel(x, y))
                            }
                        }
                        assertEquals(Color.BLUE, crop.getPixel(128, 128))
                    } finally {
                        crop.recycle()
                    }
                }
            } finally {
                frame.recycle()
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun qualityCheckStillCorrectsRollWhenThereIsRoom() {
        val frame = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frame)
            val paint = Paint().apply { color = Color.WHITE }
            canvas.drawCircle(188f, 350f, 8f, paint)
            canvas.drawCircle(292f, 290f, 8f, paint)
            val crop = checkNotNull(createFaceLivenessCrop(frame, Rect(150, 200, 330, 440), 1f, 30f))
            try {
                assertEquals(Color.WHITE, crop.getPixel(64, 128))
                assertEquals(Color.WHITE, crop.getPixel(192, 128))
            } finally {
                crop.recycle()
            }
        } finally {
            frame.recycle()
        }
    }

    @Test
    fun fullFrameQualityCropBelongsToWorkerAndLeavesCameraFrameIntact() {
        val frame = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        try {
            for (roll in listOf(0f, 0.1f, -15f)) {
                val crop = checkNotNull(createFaceLivenessCrop(frame, Rect(0, 0, 256, 256), 1f, roll))
                assertNotSame(frame, crop)
                crop.recycle()
                assertFalse(frame.isRecycled)
            }
        } finally {
            frame.recycle()
        }
    }

    @Test
    fun invalidGeometryCannotFallBackToAnUnrotatedFace() {
        val frame = Bitmap.createBitmap(256, 384, Bitmap.Config.ARGB_8888)
        try {
            val face = Rect(0, 50, 256, 306)
            for (roll in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
                assertNull(createFaceLivenessCrop(frame, face, 1f, roll))
            }
            assertNull(createFaceLivenessCrop(frame, Rect(-1, 50, 255, 306), 1f, 5f))
            assertNull(createFaceLivenessCrop(frame, Rect(0, 50, 256, 385), 1f, -5f))
            assertNull(createFaceLivenessCrop(frame, face, Float.NaN, 5f))
        } finally {
            frame.recycle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun closeVisibleFacesKeepTheirShapeAndFullHeightWithoutPadding() {
        for (portrait in listOf(true, false)) {
            val frame = Bitmap.createBitmap(if (portrait) 720 else 1280, if (portrait) 1280 else 720, Bitmap.Config.ARGB_8888)
            val face = if (portrait) Rect(100, 300, 600, 1030) else Rect(300, 100, 1030, 600)
            try {
                frame.eraseColor(Color.GREEN)
                val bounds = checkNotNull(faceLivenessCropBounds(face, frame.width, frame.height, 1f))
                assertTrue(bounds.contains(face))
                assertTrue(Rect(0, 0, frame.width, frame.height).contains(bounds))
                val crop = checkNotNull(createFaceLivenessCrop(frame, face, 1f, 6f))
                try {
                    assertEquals(256, maxOf(crop.width, crop.height))
                    assertEquals(252, minOf(crop.width, crop.height))
                    assertEquals(portrait, crop.height > crop.width)
                    assertEquals(Color.GREEN, crop.getPixel(0, 0))
                    assertEquals(Color.GREEN, crop.getPixel(crop.width - 1, crop.height - 1))
                } finally {
                    crop.recycle()
                }
            } finally {
                frame.recycle()
            }
        }
    }
}
