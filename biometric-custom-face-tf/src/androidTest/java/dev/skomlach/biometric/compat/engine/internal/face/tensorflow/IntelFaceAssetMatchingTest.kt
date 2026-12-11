package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import dev.skomlach.biometric.compat.custom.SoftwareBiometricWorkSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Exercises detector, alignment, native model inference and the match decision in the test APK.
 * Frames and reference vectors live in this test's memory. It never starts an authentication flow.
 */
class IntelFaceAssetMatchingTest {
    @Test
    fun genuineVariantsMatchAndDistinctIdentitiesAreRejected() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val model = TFLiteObjectDetectionAPIModel.createIntelManaged(
            instrumentation.targetContext.assets,
            TfBackendSelection(TfBackend.CPU, threads = 2, reason = "Android photo fixture"),
            cpuThreads = 2
        )
        val detector = newDetector()
        try {
            assertTrue("Intel 0095 failed to initialize", model.waitUntilReady(timeoutMs = 10_000))
            TestPortraitFrames(instrumentation.context.assets).use { frames ->
                val reference = TestPortrait.entries.associateWith { identity ->
                    frames.withPortrait(identity, row = 0) { embed(detector, model, it, "$identity reference") }
                }
                val probe = TestPortrait.entries.associateWith { identity ->
                    frames.withPortrait(identity, row = 1) { embed(detector, model, it, "$identity variant") }
                }

                val genuine = TestPortrait.entries.associateWith { identity ->
                    distance(reference.getValue(identity), probe.getValue(identity))
                }
                val twinToOtherTwin = distance(
                    reference.getValue(TestPortrait.FIRST_TWIN), probe.getValue(TestPortrait.SECOND_TWIN)
                )
                val otherTwinToTwin = distance(
                    reference.getValue(TestPortrait.SECOND_TWIN), probe.getValue(TestPortrait.FIRST_TWIN)
                )
                val unrelatedToTwin = distance(
                    reference.getValue(TestPortrait.FIRST_TWIN), probe.getValue(TestPortrait.UNRELATED)
                )
                val twinToUnrelated = distance(
                    reference.getValue(TestPortrait.UNRELATED), probe.getValue(TestPortrait.FIRST_TWIN)
                )

                Log.i(TAG, "Synthetic distances: genuine=$genuine, twins=$twinToOtherTwin/$otherTwinToTwin, " +
                    "unrelated=$unrelatedToTwin/$twinToUnrelated")
                for ((identity, score) in genuine) {
                    assertEquals("Genuine $identity distance $score", FaceAuthenticationAttemptOutcome.SUCCESS,
                        evaluate(score))
                }
                for (score in listOf(twinToOtherTwin, otherTwinToTwin, unrelatedToTwin, twinToUnrelated)) {
                    assertEquals("Distinct synthetic identity distance $score", FaceAuthenticationAttemptOutcome.RETRY,
                        evaluate(score))
                }
            }
        } finally {
            detector.close()
            model.close()
        }
    }

    @Test
    fun enrollmentSkipsTwoDetectedFacesAndResumesOnOneFace() {
        val detector = newDetector()
        try {
            val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
            TestPortraitFrames(testAssets).use { frames ->
                val capture = FaceCaptureSession(SoftwareBiometricWorkSession())
                frames.withPair(TestPortrait.FIRST_TWIN, TestPortrait.UNRELATED) { bitmap ->
                    val count = detect(detector, bitmap).size
                    assertEquals("ML Kit must see two distinct faces in the same enrollment frame", 2, count)
                    assertFalse(capture.enqueueEnrollmentFrame(count, nowMs = 0L, onDiscontinuity = {}) {
                        error("Ambiguous frame reached enrollment")
                    })
                    assertEquals(FaceCaptureGap.AMBIGUOUS_ENROLLMENT, capture.consumeDiscontinuity())
                    assertFalse(capture.enqueueEnrollmentFrame(count, nowMs = 300L, onDiscontinuity = {}) {
                        error("A frame with multiple distinct faces reached enrollment")
                    })
                    assertEquals(FaceCaptureGap.MULTIPLE_ENROLLMENT_FACES, capture.consumeDiscontinuity())
                }
                frames.withPortrait(TestPortrait.FIRST_TWIN, row = 0) { bitmap ->
                    val count = detect(detector, bitmap).size
                    assertTrue(capture.enqueueEnrollmentFrame(count, nowMs = 400L, onDiscontinuity = {}) { ticket ->
                        assertTrue(capture.owns(ticket))
                    })
                    capture.releaseFrame()
                }
            }
        } finally {
            detector.close()
        }
    }

    private fun newDetector(): FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .build()
    )

    private fun detect(detector: FaceDetector, bitmap: Bitmap): List<Face> =
        Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)), 15, TimeUnit.SECONDS)

    private fun embed(
        detector: FaceDetector,
        model: TFLiteObjectDetectionAPIModel,
        bitmap: Bitmap,
        label: String
    ): FloatArray {
        val faces = detect(detector, bitmap)
        assertEquals("Expected one ML Kit face for $label", 1, faces.size)
        val face = faces.single()
        val aligned = checkNotNull(alignIntelFace(bitmap, face)) {
            val landmarks = mapOf(
                "rightEye" to FaceLandmark.RIGHT_EYE,
                "leftEye" to FaceLandmark.LEFT_EYE,
                "noseBase" to FaceLandmark.NOSE_BASE,
                "rightMouth" to FaceLandmark.MOUTH_RIGHT,
                "leftMouth" to FaceLandmark.MOUTH_LEFT
            ).mapValues { (_, type) -> face.getLandmark(type)?.position }
            "Intel alignment rejected synthetic portrait $label: ${bitmap.width}x${bitmap.height}, " +
                "yaw=${face.headEulerAngleY}, pitch=${face.headEulerAngleX}, roll=${face.headEulerAngleZ}, landmarks=$landmarks"
        }
        try {
            val result = model.recognizeImage(aligned, storeExtra = true).single()
            val vectors = checkNotNull(result.extra as? Array<*>) { "Intel returned no vector for $label" }
            val vector = checkNotNull(vectors.singleOrNull() as? FloatArray) {
                "Intel returned an invalid vector for $label"
            }
            assertEquals("Unexpected Intel embedding dimension", FaceEmbeddingSpace.INTEL.dimensions, vector.size)
            return vector
        } finally {
            aligned.recycle()
        }
    }

    private fun distance(reference: FloatArray, probe: FloatArray): Float {
        var squaredDistance = 0f
        for (index in reference.indices) {
            val difference = reference[index] - probe[index]
            squaredDistance += difference * difference
        }
        return sqrt(squaredDistance)
    }

    private fun evaluate(distance: Float): FaceAuthenticationAttemptOutcome =
        evaluateFaceAuthenticationAttempt(
            state = FaceAuthenticationAttemptState(),
            candidateId = "synthetic-reference",
            distance = distance,
            maximumDistance = TensorFlowFaceConfig().maxDistanceThresholds,
            requiredConsecutiveMatches = 1
        ).outcome

    private companion object {
        const val TAG = "FaceTfAssetTest"
    }
}

private enum class TestPortrait {
    FIRST_TWIN,
    SECOND_TWIN,
    UNRELATED
}

/** Bounded test frame source. Only the instrumentation APK can load this asset. */
private class TestPortraitFrames(assets: AssetManager) : AutoCloseable {
    private val sheet = assets.open("facetf-fixtures/synthetic-portrait-sheet.png").use {
        checkNotNull(BitmapFactory.decodeStream(it)) { "Unable to decode the synthetic portrait sheet" }
    }
    private val frameWidth = sheet.width / TestPortrait.entries.size
    private val frameHeight = sheet.height / 2

    fun <T> withPortrait(identity: TestPortrait, row: Int, consume: (Bitmap) -> T): T {
        val frame = Bitmap.createBitmap(sheet, identity.ordinal * frameWidth, row * frameHeight, frameWidth, frameHeight)
        try {
            return consume(frame)
        } finally {
            frame.recycle()
        }
    }

    fun <T> withPair(first: TestPortrait, second: TestPortrait, consume: (Bitmap) -> T): T {
        val pair = Bitmap.createBitmap(frameWidth * 2, frameHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(pair)
            withPortrait(first, 0) { canvas.drawBitmap(it, null, Rect(0, 0, frameWidth, frameHeight), null) }
            withPortrait(second, 0) {
                canvas.drawBitmap(it, null, Rect(frameWidth, 0, frameWidth * 2, frameHeight), null)
            }
            return consume(pair)
        } finally {
            pair.recycle()
        }
    }

    override fun close() {
        sheet.recycle()
    }
}
