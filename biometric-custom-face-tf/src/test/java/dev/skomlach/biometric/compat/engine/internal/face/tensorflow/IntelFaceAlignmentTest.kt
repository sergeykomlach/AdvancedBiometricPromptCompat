package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import com.google.mlkit.vision.face.FaceLandmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class IntelFaceAlignmentTest {
    // Intel's published grid, expressed in 128 × 128 output pixels.
    private val targets = listOf(
        IntelFacePoint(40.3928, 59.08148571428571),
        IntelFacePoint(87.37573333333334, 59.08148571428571),
        IntelFacePoint(64.0336, 81.98468571428572),
        IntelFacePoint(44.7324, 105.56057142857142),
        IntelFacePoint(83.63986666666666, 105.56057142857142)
    )

    private fun sourcePose(point: IntelFacePoint): IntelFacePoint {
        val roll = 0.27
        return IntelFacePoint(
            x = 150.0 + 1.7 * (cos(roll) * point.x - sin(roll) * point.y),
            y = 110.0 + 1.7 * (sin(roll) * point.x + cos(roll) * point.y)
        )
    }

    @Test
    fun leastSquaresRecoversRotationScaleAndTranslation() {
        val observed = targets.map(::sourcePose)
        val alignment = checkNotNull(fitIntelFaceAlignment(observed, 512, 512))

        observed.zip(targets).forEach { (source, expected) ->
            val actual = alignment.map(source)
            assertEquals(expected.x, actual.x, 1e-8)
            assertEquals(expected.y, actual.y, 1e-8)
        }
    }

    @Test
    fun smallLandmarkNoiseStillProducesAStableCrop() {
        val observed = targets.mapIndexed { index, target ->
            val source = sourcePose(target)
            IntelFacePoint(source.x + index - 2.0, source.y + if (index % 2 == 0) -1.5 else 1.5)
        }
        val alignment = checkNotNull(fitIntelFaceAlignment(observed, 512, 512))

        observed.zip(targets).forEach { (source, expected) ->
            val actual = alignment.map(source)
            assertEquals(expected.x, actual.x, 2.0)
            assertEquals(expected.y, actual.y, 2.0)
        }
    }

    @Test
    fun mlKitAnatomicalLabelsKeepTheMissingMouthSlot() {
        val observations = mapOf(
            FaceLandmark.RIGHT_EYE to targets[0],
            FaceLandmark.LEFT_EYE to targets[1],
            FaceLandmark.NOSE_BASE to targets[2],
            FaceLandmark.MOUTH_RIGHT to targets[3],
            FaceLandmark.MOUTH_LEFT to targets[4]
        )

        assertEquals(targets, readIntelFaceLandmarks(observations::get))
        assertEquals(
            targets.dropLast(1) + listOf(null),
            readIntelFaceLandmarks((observations - FaceLandmark.MOUTH_LEFT)::get)
        )
        assertNull(readIntelFaceLandmarks((observations - FaceLandmark.RIGHT_EYE)::get))
        assertNull(readIntelFaceLandmarks((observations - FaceLandmark.NOSE_BASE)::get))
        assertNull(readIntelFaceLandmarks((observations - FaceLandmark.MOUTH_RIGHT - FaceLandmark.MOUTH_LEFT)::get))
    }

    @Test
    fun imageSideLabelsFromAndroidMlKitProduceTheSamePhysicalLandmarkOrder() {
        // Observed in the asset fixture on Android with a centered face at 512 × 512.
        val imageLeftEye = IntelFacePoint(219.95944, 233.0037)
        val imageRightEye = IntelFacePoint(301.4999, 230.21829)
        val nose = IntelFacePoint(260.32108, 276.54642)
        val imageLeftMouth = IntelFacePoint(231.11728, 323.50348)
        val imageRightMouth = IntelFacePoint(297.61652, 320.4561)
        val observations = mapOf(
            FaceLandmark.LEFT_EYE to imageLeftEye,
            FaceLandmark.RIGHT_EYE to imageRightEye,
            FaceLandmark.NOSE_BASE to nose,
            FaceLandmark.MOUTH_LEFT to imageLeftMouth,
            FaceLandmark.MOUTH_RIGHT to imageRightMouth
        )
        val anatomicalLabels = observations + mapOf(
            FaceLandmark.LEFT_EYE to imageRightEye,
            FaceLandmark.RIGHT_EYE to imageLeftEye,
            FaceLandmark.MOUTH_LEFT to imageRightMouth,
            FaceLandmark.MOUTH_RIGHT to imageLeftMouth
        )
        val imageSide = checkNotNull(readIntelFaceLandmarks(observations::get))
        assertEquals(listOf(imageLeftEye, imageRightEye, nose, imageLeftMouth, imageRightMouth), imageSide)
        assertEquals(imageSide, readIntelFaceLandmarks(anatomicalLabels::get))
        val alignment = checkNotNull(fitIntelFaceAlignment(imageSide, 512, 512, yawDegrees = -1.086f))
        assertEquals(64.0, alignment.map(nose).x, 3.0)
        assertEquals(82.0, alignment.map(nose).y, 3.0)

        val mixedLabels = observations + mapOf(
            FaceLandmark.MOUTH_LEFT to imageRightMouth,
            FaceLandmark.MOUTH_RIGHT to imageLeftMouth
        )
        val mixed = checkNotNull(readIntelFaceLandmarks(mixedLabels::get))
        assertNull(fitIntelFaceAlignment(mixed, 512, 512, yawDegrees = -1.086f))
    }

    @Test
    fun moderateYawUsesOnlyTheFourObservedLandmarksOnEitherSide() {
        val observed = targets.map(::sourcePose)
        listOf(3 to -17f, 4 to 19f).forEach { (missingIndex, yawDegrees) ->
            val partial = observed.mapIndexed { index, point -> point.takeUnless { index == missingIndex } }
            val alignment = checkNotNull(fitIntelFaceAlignment(partial, 512, 512, yawDegrees))
            checkNotNull(fitIntelFaceAlignment(partial, 512, 512, -yawDegrees))
            partial.forEachIndexed { index, point ->
                if (point != null) {
                    val actual = alignment.map(point)
                    assertEquals(targets[index].x, actual.x, 1e-8)
                    assertEquals(targets[index].y, actual.y, 1e-8)
                }
            }
        }
    }

    @Test
    fun missingMouthFallbackRejectsAnUnexpectedYawOrInvalidGeometry() {
        val observed = targets.map { IntelFacePoint(it.x + 60.0, it.y + 100.0) }
        val imageLeftMouthOnly = observed.dropLast(1) + listOf(null)
        val wrongCorner = imageLeftMouthOnly.toMutableList().also { it[3] = observed[4] }
        val mirrored = imageLeftMouthOnly.map { it?.copy(x = 320.0 - it.x) }
        val noMouth = observed.take(3) + listOf(null, null)

        assertNull(fitIntelFaceAlignment(imageLeftMouthOnly, 320, 320, yawDegrees = 0f))
        assertNull(fitIntelFaceAlignment(imageLeftMouthOnly, 320, 320, yawDegrees = 40f))
        assertNull(fitIntelFaceAlignment(imageLeftMouthOnly, 320, 320, yawDegrees = Float.NaN))
        assertNull(fitIntelFaceAlignment(wrongCorner, 320, 320, yawDegrees = 19f))
        assertNull(fitIntelFaceAlignment(mirrored, 320, 320, yawDegrees = 19f))
        assertNull(fitIntelFaceAlignment(noMouth, 320, 320, yawDegrees = 19f))
    }

    @Test
    fun rejectsMalformedAndMirroredLandmarks() {
        val centered = targets.map { IntelFacePoint(it.x + 60.0, it.y + 100.0) }
        val malformed = centered.toMutableList().also {
            it[2] = it[2].copy(x = Double.NaN)
        }
        val duplicateEyes = centered.toMutableList().also { it[1] = it[0] }
        val mirrored = centered.map { it.copy(x = 320.0 - it.x) }
        val swappedCorners = centered.toMutableList().also {
            it[3] = centered[4]
            it[4] = centered[3]
        }

        assertNull(fitIntelFaceAlignment(centered.dropLast(1), 320, 320))
        assertNull(fitIntelFaceAlignment(malformed, 320, 320))
        assertNull(fitIntelFaceAlignment(duplicateEyes, 320, 320))
        assertNull(fitIntelFaceAlignment(mirrored, 320, 320))
        assertNull(fitIntelFaceAlignment(swappedCorners, 320, 320))
    }

    @Test
    fun rejectsLandmarkOutlierAndCoordinatesOutsideTheFrame() {
        val centered = targets.map { IntelFacePoint(it.x + 60.0, it.y + 100.0) }
        val outlier = centered.toMutableList().also { it[2] = it[2].copy(x = it[2].x + 42.0) }
        val outsideFrame = centered.toMutableList().also { it[2] = it[2].copy(x = 320.0) }

        assertNull(fitIntelFaceAlignment(outlier, 320, 320, yawDegrees = 19f))
        assertNull(fitIntelFaceAlignment(outsideFrame, 320, 320))
    }

    @Test
    fun smallFrameEdgePaddingPreservesAlignmentButClippedFaceCoreIsRejected() {
        val marginClipped = targets.map { it.copy(x = it.x - 12.0, y = it.y + 40.0) }
        val coreClipped = targets.map { it.copy(x = it.x - 20.0, y = it.y + 40.0) }
        val alignment = checkNotNull(fitIntelFaceAlignment(marginClipped, 320, 320))

        marginClipped.zip(targets).forEach { (source, target) ->
            val actual = alignment.map(source)
            assertEquals(target.x, actual.x, 1e-8)
            assertEquals(target.y, actual.y, 1e-8)
        }
        assertNull(fitIntelFaceAlignment(coreClipped, 320, 320))
    }
}
