package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.graphics.Bitmap
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class MiniFasNetV2LivenessTest {
    @Test
    fun comparisonCannotChangeTheNextProductionCrop() {
        val face = Rect(240, 300, 420, 520)
        assertEquals(Rect(204, 256, 457, 565), miniFasNetCropBounds(face, 720, 1280, 1.4))
        assertEquals(Rect(86, 113, 574, 708), miniFasNetCropBounds(face, 720, 1280))
        val close = Rect(10, 20, 190, 380)
        assertEquals(Rect(0, 1, 200, 400), miniFasNetCropBounds(close, 200, 400, 1.4))
        for (scale in listOf(Double.NaN, Double.NEGATIVE_INFINITY, 0.999, 2.71, Double.POSITIVE_INFINITY)) {
            assertNull(miniFasNetCropBounds(face, 720, 1280, scale))
        }
    }

    @Test
    fun invalidComparisonBoundsCannotRecycleOrReadOutsideTheCameraFrame() {
        val frame = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        try {
            for (invalid in listOf(Rect(), Rect(-1, 0, 20, 20), Rect(0, 0, 321, 240), Rect(0, 0, 320, 241))) {
                assertNull(createMiniFasNetInput(frame, invalid))
                assertFalse(frame.isRecycled)
            }
        } finally {
            frame.recycle()
        }
    }

    @Test
    fun cropUsesVendorScaleAndInclusiveEndpoints() {
        assertEquals(
            Rect(86, 113, 574, 708),
            miniFasNetCropBounds(Rect(240, 300, 420, 520), 720, 1280)
        )
    }

    @Test
    fun cropShiftsAtEdgesAndOnlyScalesDownToFitFrame() {
        assertEquals(
            Rect(423, 0, 640, 487),
            miniFasNetCropBounds(Rect(550, 5, 630, 185), 640, 960)
        )
        assertEquals(
            Rect(0, 1, 200, 400),
            miniFasNetCropBounds(Rect(10, 20, 190, 380), 200, 400)
        )
        assertNull(miniFasNetCropBounds(Rect(-1, 20, 190, 380), 200, 400))
        assertNull(miniFasNetCropBounds(Rect(80, 30, 80, 70), 200, 400))
    }

    @Test
    fun recyclingFullFrameCropDoesNotRecycleCameraFrame() {
        val frame = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            val crop = checkNotNull(createMiniFasNetCrop(frame, Rect(0, 0, 80, 80)))
            try {
                assertEquals(80, crop.width)
                assertEquals(80, crop.height)
                assertNotSame(frame, crop)
            } finally {
                if (crop !== frame) crop.recycle()
            }
            assertFalse(frame.isRecycled)
        } finally {
            frame.recycle()
        }
    }

    @Test
    fun inputUsesUnnormalizedPlanarBgr() {
        assertEquals(80, MINI_FAS_NET_INPUT_SIZE)
        val planeSize = 80 * 80
        val pixels = IntArray(planeSize).apply {
            this[0] = 0xFF113355.toInt()
            this[1] = 0xFF224466.toInt()
        }
        val input = ByteBuffer.allocateDirect(3 * planeSize * Float.SIZE_BYTES)
        input.position(Float.SIZE_BYTES)
        writeMiniFasNetInput(pixels, input)

        assertEquals(0, input.position())
        assertEquals(ByteOrder.nativeOrder(), input.order())
        assertEquals(3 * planeSize * Float.SIZE_BYTES, input.limit())
        val values = input.asFloatBuffer()
        assertEquals(85f, values[0], 0f)
        assertEquals(102f, values[1], 0f)
        assertEquals(51f, values[planeSize], 0f)
        assertEquals(68f, values[planeSize + 1], 0f)
        assertEquals(17f, values[2 * planeSize], 0f)
        assertEquals(34f, values[2 * planeSize + 1], 0f)
    }

    @Test
    fun scoreUsesBothSpoofClassesAndTheLowerBoundFromLiveConfidence() {
        assertEquals(0.04f, miniFasNetSpoofScore(floatArrayOf(0.01f, 0.96f, 0.03f)), 1e-6f)
        assertEquals(0.92f, miniFasNetSpoofScore(floatArrayOf(0.01f, 0.08f, 0.91f)), 1e-6f)
        assertEquals(0.94f, miniFasNetSpoofScore(floatArrayOf(0.77f, 0.06f, 0.17f)), 1e-6f)
        val nearCutoffScore = miniFasNetSpoofScore(floatArrayOf(0.04f, 0.9148f, 0.0448f))
        assertEquals(0.0852f, nearCutoffScore, 1e-6f)
        assertTrue(nearCutoffScore > 0.085f)
    }

    @Test
    fun malformedProbabilitiesAreUnavailable() {
        val invalidOutputs = listOf(
            floatArrayOf(0f, 1f),
            floatArrayOf(0f, 1f, Float.NaN),
            floatArrayOf(Float.POSITIVE_INFINITY, 1f, 0f),
            floatArrayOf(-0.1f, 1f, 0.1f),
            floatArrayOf(0f, 1.1f, 0f),
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(0.1f, 0.99f, 0f)
        )
        for (output in invalidOutputs) {
            assertEquals(Float.MAX_VALUE, miniFasNetSpoofScore(output), 0f)
        }
    }

    @Test
    fun effectiveThresholdCapsLegacyValuesAndAllowsStricterSettings() {
        val defaults = TensorFlowFaceConfig(forceDeviceClass = DevicePerformanceClass.MID_RANGE)
        assertTrue(defaults.requireAntiSpoofingForAuthentication)
        assertEquals(0.085f, MINI_FAS_NET_MAX_SPOOF_SCORE, 0f)
        assertEquals(0.085f, TfLiteBackendHelper.resolveEffectiveConfig(defaults).antiSpoofingScoreThreshold, 1e-6f)
        for (looseThreshold in listOf(0.28f, 1f)) {
            val loose = defaults.copy(antiSpoofingScoreThreshold = looseThreshold)
            assertEquals(0.085f, TfLiteBackendHelper.resolveEffectiveConfig(loose).antiSpoofingScoreThreshold, 1e-6f)
            val strict = loose.copy(performanceProfile = TensorFlowPerformanceProfile.STRICT)
            assertEquals(0.065f, TfLiteBackendHelper.resolveEffectiveConfig(strict).antiSpoofingScoreThreshold, 1e-6f)
        }
        val custom = defaults.copy(antiSpoofingScoreThreshold = 0.04f)
        assertEquals(0.04f, TfLiteBackendHelper.resolveEffectiveConfig(custom).antiSpoofingScoreThreshold, 1e-6f)
    }

    @Test
    fun scoreAtThresholdIsDeniedByTheRequiredWindow() {
        val config = TfLiteBackendHelper.resolveEffectiveConfig(
            TensorFlowFaceConfig(forceDeviceClass = DevicePerformanceClass.MID_RANGE)
        )
        val window = FaceAntiSpoofingWindow(
            config.antiSpoofingWindowSize,
            config.antiSpoofingMinFramesToDecide,
            config.antiSpoofingScoreThreshold
        )
        val score = miniFasNetSpoofScore(floatArrayOf(0.085f, 0.915f, 0f))
        assertEquals(config.antiSpoofingScoreThreshold, score, 0f)
        repeat(config.antiSpoofingMinFramesToDecide - 1) {
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(score))
        }
        val decision = window.add(score)
        assertEquals(FaceAntiSpoofingDecision.SPOOF, decision)
        assertFalse(isFaceLivenessAccepted(decision, config.base.requireAntiSpoofingForAuthentication))
    }

    @Test
    fun invalidInferenceClearsLiveEvidenceBeforeTheNextDecision() {
        val config = TfLiteBackendHelper.resolveEffectiveConfig(
            TensorFlowFaceConfig(forceDeviceClass = DevicePerformanceClass.MID_RANGE)
        )
        val window = FaceAntiSpoofingWindow(
            config.antiSpoofingWindowSize,
            config.antiSpoofingMinFramesToDecide,
            config.antiSpoofingScoreThreshold
        )
        val liveScore = miniFasNetSpoofScore(floatArrayOf(0.02f, 0.95f, 0.03f))
        repeat(config.antiSpoofingMinFramesToDecide - 1) {
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(liveScore))
        }
        val unavailable = window.add(miniFasNetSpoofScore(floatArrayOf(0f, Float.NaN, 0f)))
        assertEquals(FaceAntiSpoofingDecision.UNAVAILABLE, unavailable)
        assertFalse(isFaceLivenessAccepted(unavailable, config.base.requireAntiSpoofingForAuthentication))
        repeat(config.antiSpoofingMinFramesToDecide - 1) {
            assertEquals(FaceAntiSpoofingDecision.PENDING, window.add(liveScore))
        }
        assertEquals(FaceAntiSpoofingDecision.PASS, window.add(liveScore))
    }
}
